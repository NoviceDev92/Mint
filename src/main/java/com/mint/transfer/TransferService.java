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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Core Transfer engine implementing double-entry bookkeeping,
 * deterministic pessimistic locking (deadlock prevention), and idempotent request processing.
 */
@Service
public class TransferService {

    private final AccountRepository accountRepository;
    private final TransferRepository transferRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final UserRepository userRepository;
    private final IdempotencyService idempotencyService;
    private final com.mint.account.AccountCacheService accountCacheService;

    public TransferService(AccountRepository accountRepository,
                           TransferRepository transferRepository,
                           LedgerEntryRepository ledgerEntryRepository,
                           UserRepository userRepository,
                           IdempotencyService idempotencyService,
                           com.mint.account.AccountCacheService accountCacheService) {
        this.accountRepository = accountRepository;
        this.transferRepository = transferRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
        this.userRepository = userRepository;
        this.idempotencyService = idempotencyService;
        this.accountCacheService = accountCacheService;
    }

    /**
     * Executes a financial transfer with full idempotency, row-level locking, and double-entry accounting.
     * Incorporates Redis two-tier idempotency (in-flight lock + RAM result cache) and account cache eviction.
     */
    @Transactional
    public TransferResponse executeTransfer(String userEmail, UUID idempotencyKey, TransferRequest request) {
        // 1. Fast RAM check: return immediately if response is already cached in Redis
        Optional<TransferResponse> cachedResponse = idempotencyService.getCachedResponse(idempotencyKey);
        if (cachedResponse.isPresent()) {
            return cachedResponse.get();
        }

        // 2. In-flight Lock: Acquire distributed mutex to block concurrent double-submissions
        boolean lockAcquired = idempotencyService.acquireLock(idempotencyKey, java.time.Duration.ofSeconds(30));
        if (!lockAcquired) {
            throw new ConcurrentRequestException("A transfer with idempotency key " + idempotencyKey + " is currently in progress");
        }

        try {
            // 3. PostgreSQL fallback check (in case cached response expired but DB transaction committed)
            Optional<Transfer> existingTransfer = transferRepository.findByIdempotencyKey(idempotencyKey);
            if (existingTransfer.isPresent()) {
                TransferResponse response = TransferResponse.fromEntity(existingTransfer.get());
                idempotencyService.cacheResponseAndReleaseLock(idempotencyKey, response, java.time.Duration.ofHours(24));
                return response;
            }

            // 4. Pre-flight Validation
            UUID sourceId = request.getSourceAccountId();
            UUID destId = request.getDestinationAccountId();

            if (sourceId.equals(destId)) {
                throw new SelfTransferNotAllowedException("Source and destination accounts cannot be identical");
            }

            User user = userRepository.findByEmail(userEmail)
                    .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userEmail));

            // 5. Deadlock Prevention via Deterministic Lock Ordering
            // By always acquiring locks in lexical UUID order (min UUID first, max UUID second),
            // we guarantee two concurrent cross-transfers (A->B and B->A) never deadlock waiting for each other.
            UUID firstLockId = sourceId.compareTo(destId) < 0 ? sourceId : destId;
            UUID secondLockId = sourceId.compareTo(destId) < 0 ? destId : sourceId;

            Account firstAccount = accountRepository.findByIdForUpdate(firstLockId)
                    .orElseThrow(() -> new ResourceNotFoundException("Account not found with ID: " + firstLockId));
            Account secondAccount = accountRepository.findByIdForUpdate(secondLockId)
                    .orElseThrow(() -> new ResourceNotFoundException("Account not found with ID: " + secondLockId));

            Account sourceAccount = firstAccount.getId().equals(sourceId) ? firstAccount : secondAccount;
            Account destinationAccount = firstAccount.getId().equals(destId) ? firstAccount : secondAccount;

            // 6. Security Authorization Check: Verify caller owns the source account
            if (!sourceAccount.getUserId().equals(user.getId()) && !"ROLE_ADMIN".equals(user.getRole())) {
                throw new UnauthorizedAccountAccessException("You do not have permission to debit from account: " + sourceId);
            }

            // 7. Account State & Currency Validation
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

            // 8. Balance Check
            if (sourceAccount.getBalance().compareTo(request.getAmount()) < 0) {
                throw new InsufficientFundsException(String.format(
                        "Insufficient funds: available balance is %s, requested transfer amount is %s",
                        sourceAccount.getBalance(), request.getAmount()));
            }

            // 9. Persist Initial Transfer Record
            Transfer transfer = new Transfer(
                    UUID.randomUUID(),
                    idempotencyKey,
                    sourceId,
                    destId,
                    request.getAmount(),
                    requestCurrency
            );
            transfer = transferRepository.save(transfer);

            // 10. Execute Double-Entry Balance Updates
            sourceAccount.debit(request.getAmount());
            destinationAccount.credit(request.getAmount());
            accountRepository.save(sourceAccount);
            accountRepository.save(destinationAccount);

            // 11. Append Immutable Double-Entry Ledger Lines
            // Entry 1: Source Account DEBIT
            LedgerEntry debitEntry = new LedgerEntry(
                    UUID.randomUUID(),
                    sourceAccount,
                    transfer,
                    Direction.DEBIT,
                    request.getAmount()
            );
            ledgerEntryRepository.save(debitEntry);

            // Entry 2: Destination Account CREDIT
            LedgerEntry creditEntry = new LedgerEntry(
                    UUID.randomUUID(),
                    destinationAccount,
                    transfer,
                    Direction.CREDIT,
                    request.getAmount()
            );
            ledgerEntryRepository.save(creditEntry);

            // 12. Mark Transfer as COMPLETED
            transfer.markCompleted();
            transfer = transferRepository.save(transfer);

            TransferResponse response = TransferResponse.fromEntity(transfer);

            // 13. Schedule Redis result caching, lock release, and account cache eviction strictly AFTER_COMMIT
            runAfterCommit(idempotencyKey, () -> {
                idempotencyService.cacheResponseAndReleaseLock(idempotencyKey, response, Duration.ofHours(24));
                accountCacheService.evictAll(List.of(sourceId, destId));
            });

            return response;
        } catch (Exception ex) {
            // Ensure in-flight lock is released if transaction fails
            idempotencyService.releaseLock(idempotencyKey);
            throw ex;
        }
    }

    /**
     * Executes Redis cache updates and evictions only after the PostgreSQL transaction commits.
     * If the transaction rolls back at commit time, releases the idempotency lock without caching.
     */
    private void runAfterCommit(UUID idempotencyKey, Runnable afterCommitAction) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            afterCommitAction.run();
            return;
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                afterCommitAction.run();
            }

            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    idempotencyService.releaseLock(idempotencyKey);
                }
            }
        });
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

        if (!isParticipant && !"ROLE_ADMIN".equals(user.getRole())) {
            throw new UnauthorizedAccountAccessException("You do not have permission to view this transfer");
        }

        return TransferResponse.fromEntity(transfer);
    }
}
