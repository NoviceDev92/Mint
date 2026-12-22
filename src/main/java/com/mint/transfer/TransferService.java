package com.mint.transfer;

import com.mint.account.Account;
import com.mint.account.AccountRepository;
import com.mint.auth.User;
import com.mint.auth.UserRepository;
import com.mint.common.exception.*;
import com.mint.ledger.Direction;
import com.mint.ledger.LedgerEntry;
import com.mint.ledger.LedgerEntryRepository;
import com.mint.transfer.dto.TransferRequest;
import com.mint.transfer.dto.TransferResponse;
import com.mint.transfer.IdempotencyService.CachedResult;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Core Transfer engine implementing double-entry bookkeeping,
 * deterministic pessimistic locking (deadlock prevention), and idempotent request processing.
 */
@Service
public class TransferService {

    private static final Duration LOCK_TTL = Duration.ofSeconds(30);
    private static final Duration RESULT_TTL = Duration.ofHours(24);

    private final AccountRepository accountRepository;
    private final TransferRepository transferRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final UserRepository userRepository;
    private final IdempotencyService idempotencyService;
    private final com.mint.account.AccountCacheService accountCacheService;
    private final TransactionTemplate writeTransaction;
    private final TransactionTemplate replayTransaction;

    private final com.mint.common.SecurityAuditLog auditLog;

    public TransferService(AccountRepository accountRepository,
                           TransferRepository transferRepository,
                           LedgerEntryRepository ledgerEntryRepository,
                           UserRepository userRepository,
                           IdempotencyService idempotencyService,
                           com.mint.account.AccountCacheService accountCacheService,
                           PlatformTransactionManager transactionManager,
                           com.mint.common.SecurityAuditLog auditLog) {
        this.auditLog = auditLog;
        this.accountRepository = accountRepository;
        this.transferRepository = transferRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
        this.userRepository = userRepository;
        this.idempotencyService = idempotencyService;
        this.accountCacheService = accountCacheService;
        this.writeTransaction = new TransactionTemplate(transactionManager);
        this.replayTransaction = new TransactionTemplate(transactionManager);
        this.replayTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.replayTransaction.setReadOnly(true);
    }

    /**
     * Executes a financial transfer with full idempotency, row-level locking, and double-entry accounting.
     * Deliberately not @Transactional: a Redis cache hit returns without touching PostgreSQL, and
     * Redis writes happen only after the database transaction has committed.
     */
    public TransferResponse executeTransfer(String userEmail, UUID idempotencyKey, TransferRequest request) {
        String requestHash = RequestHasher.hash(request);

        Optional<CachedResult> cached = idempotencyService.getCachedResponse(idempotencyKey);
        if (cached.isPresent()) {
            assertSamePayload(idempotencyKey, cached.get().requestHash(), requestHash);
            return cached.get().response();
        }

        if (!idempotencyService.acquireLock(idempotencyKey, LOCK_TTL)) {
            throw new ConcurrentRequestException("A transfer with idempotency key " + idempotencyKey + " is currently in progress");
        }

        TransferResponse response;
        try {
            response = executeOrReplay(userEmail, idempotencyKey, requestHash, request);
        } catch (RuntimeException ex) {
            idempotencyService.releaseLock(idempotencyKey);
            throw ex;
        }

        idempotencyService.cacheResponseAndReleaseLock(idempotencyKey, requestHash, response, RESULT_TTL);
        accountCacheService.evictAll(List.of(response.getSourceAccountId(), response.getDestinationAccountId()));
        return response;
    }

    /**
     * Runs the transfer in its own transaction. If a concurrent request with the same key committed
     * first (unique violation on idempotency_key), replays that transfer from a fresh read transaction.
     */
    private TransferResponse executeOrReplay(String userEmail, UUID idempotencyKey, String requestHash, TransferRequest request) {
        try {
            return writeTransaction.execute(status -> transferInTransaction(userEmail, idempotencyKey, requestHash, request));
        } catch (DataIntegrityViolationException ex) {
            Optional<Transfer> committed = replayTransaction.execute(status -> transferRepository.findByIdempotencyKey(idempotencyKey));
            return Objects.requireNonNull(committed)
                    .map(existing -> replay(existing, requestHash))
                    .orElseThrow(() -> ex);
        }
    }

    private TransferResponse transferInTransaction(String userEmail, UUID idempotencyKey, String requestHash, TransferRequest request) {
        // PostgreSQL fallback check (Redis cache expired, flushed or unavailable but the transfer committed)
        Optional<Transfer> existingTransfer = transferRepository.findByIdempotencyKey(idempotencyKey);
        if (existingTransfer.isPresent()) {
            return replay(existingTransfer.get(), requestHash);
        }

        UUID sourceId = request.getSourceAccountId();
        UUID destId = request.getDestinationAccountId();

        if (sourceId.equals(destId)) {
            throw new SelfTransferNotAllowedException("Source and destination accounts cannot be identical");
        }

        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userEmail));

        // Deadlock prevention via deterministic lock ordering: always lock the lexically smaller UUID first,
        // so concurrent opposing transfers (A->B and B->A) never wait on each other in a cycle.
        UUID firstLockId = sourceId.compareTo(destId) < 0 ? sourceId : destId;
        UUID secondLockId = sourceId.compareTo(destId) < 0 ? destId : sourceId;

        Account firstAccount = accountRepository.findByIdForUpdate(firstLockId)
                .orElseThrow(() -> new ResourceNotFoundException("Account not found with ID: " + firstLockId));
        Account secondAccount = accountRepository.findByIdForUpdate(secondLockId)
                .orElseThrow(() -> new ResourceNotFoundException("Account not found with ID: " + secondLockId));

        Account sourceAccount = firstAccount.getId().equals(sourceId) ? firstAccount : secondAccount;
        Account destinationAccount = firstAccount.getId().equals(destId) ? firstAccount : secondAccount;

        // Least privilege: only the owner can move money out of an account. Admins are deliberately NOT
        // exempt. A support role needs to read accounts, not spend from them, and a stolen admin token
        // must not be able to drain every account in the system.
        if (!sourceAccount.getUserId().equals(user.getId())) {
            throw new UnauthorizedAccountAccessException("You do not have permission to debit from account: " + sourceId);
        }

        if (sourceAccount.isFrozen()) {
            throw new AccountFrozenException("Source account is frozen and cannot transfer funds: " + sourceId);
        }
        if (destinationAccount.isFrozen()) {
            throw new AccountFrozenException("Destination account is frozen and cannot receive funds: " + destId);
        }

        String requestCurrency = request.getCurrency().toUpperCase();
        if (!sourceAccount.getCurrency().equalsIgnoreCase(destinationAccount.getCurrency()) ||
                !sourceAccount.getCurrency().equalsIgnoreCase(requestCurrency)) {
            throw new CurrencyMismatchException(String.format(
                    "Currency mismatch: source is %s, destination is %s, requested was %s",
                    sourceAccount.getCurrency(), destinationAccount.getCurrency(), requestCurrency));
        }

        if (sourceAccount.getBalance().compareTo(request.getAmount()) < 0) {
            throw new InsufficientFundsException(String.format(
                    "Insufficient funds: available balance is %s, requested transfer amount is %s",
                    sourceAccount.getBalance(), request.getAmount()));
        }

        Transfer transfer = new Transfer(
                UUID.randomUUID(),
                idempotencyKey,
                sourceId,
                destId,
                request.getAmount(),
                requestCurrency
        );
        transfer.setRequestHash(requestHash);
        // Flush immediately so an idempotency_key race surfaces here, before any balance is touched
        transfer = transferRepository.saveAndFlush(transfer);

        sourceAccount.debit(request.getAmount());
        destinationAccount.credit(request.getAmount());
        accountRepository.save(sourceAccount);
        accountRepository.save(destinationAccount);

        ledgerEntryRepository.save(new LedgerEntry(UUID.randomUUID(), sourceAccount, transfer, Direction.DEBIT, request.getAmount()));
        ledgerEntryRepository.save(new LedgerEntry(UUID.randomUUID(), destinationAccount, transfer, Direction.CREDIT, request.getAmount()));

        transfer.markCompleted();
        transfer = transferRepository.save(transfer);

        return TransferResponse.fromEntity(transfer);
    }

    private TransferResponse replay(Transfer existing, String requestHash) {
        assertSamePayload(existing.getIdempotencyKey(), existing.getRequestHash(), requestHash);
        return TransferResponse.fromEntity(existing);
    }

    /**
     * A null stored hash means the transfer predates V5 and cannot be compared; it is replayed as before.
     */
    private void assertSamePayload(UUID idempotencyKey, String storedHash, String requestHash) {
        if (storedHash != null && !storedHash.equals(requestHash)) {
            throw new IdempotencyKeyReuseException(
                    "Idempotency key " + idempotencyKey + " was already used with a different request payload");
        }
    }

    /**
     * Retrieves the status and details of a transfer by ID.
     */
    @Transactional(readOnly = true)
    public TransferResponse getTransferById(UUID transferId, String userEmail) {
        Transfer transfer = transferRepository.findById(transferId)
                .orElseThrow(() -> new ResourceNotFoundException("Transfer not found with ID: " + transferId));

        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userEmail));

        // Check ownership against source or destination account
        Account source = accountRepository.findById(transfer.getSourceAccountId()).orElse(null);
        Account dest = accountRepository.findById(transfer.getDestinationAccountId()).orElse(null);

        boolean isParticipant = (source != null && source.getUserId().equals(user.getId())) ||
                                (dest != null && dest.getUserId().equals(user.getId()));

        if (!isParticipant) {
            if (!"ROLE_ADMIN".equals(user.getRole())) {
                throw new UnauthorizedAccountAccessException("You do not have permission to view this transfer");
            }
            // Admins may read any transfer for support, and every such read leaves an audit trail
            auditLog.event("ADMIN_CROSS_ACCOUNT_READ", java.util.Map.of(
                    "adminId", user.getId(), "resource", "transfer", "transferId", transferId));
        }

        return TransferResponse.fromEntity(transfer);
    }
}
