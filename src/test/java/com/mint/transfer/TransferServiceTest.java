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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TransferServiceTest {

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private TransferRepository transferRepository;

    @Mock
    private LedgerEntryRepository ledgerEntryRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private IdempotencyService idempotencyService;

    @Mock
    private com.mint.account.AccountCacheService accountCacheService;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private com.mint.common.SecurityAuditLog auditLog;

    @InjectMocks
    private TransferService transferService;

    private User alice;
    private User bob;
    private Account sourceAccount;
    private Account destAccount;
    private UUID idempotencyKey;

    @BeforeEach
    void setUp() {
        alice = new User(UUID.randomUUID(), "alice@mint.internal", "hashed", "Alice Doe", "ROLE_USER");
        bob = new User(UUID.randomUUID(), "bob@mint.internal", "hashed", "Bob Smith", "ROLE_USER");

        sourceAccount = new Account(UUID.randomUUID(), alice.getId(), "Alice Doe", "INR", new BigDecimal("1000.0000"));
        destAccount = new Account(UUID.randomUUID(), bob.getId(), "Bob Smith", "INR", new BigDecimal("200.0000"));

        idempotencyKey = UUID.randomUUID();

        lenient().when(idempotencyService.acquireLock(any(), any())).thenReturn(true);
        lenient().when(idempotencyService.getCachedResponse(any())).thenReturn(Optional.empty());
    }

    @Test
    void executeTransfer_happyPath_shouldPerformDoubleEntryAndAdjustBalances() {
        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.empty());
        when(userRepository.findByEmail(alice.getEmail())).thenReturn(Optional.of(alice));

        when(accountRepository.findByIdForUpdate(sourceAccount.getId())).thenReturn(Optional.of(sourceAccount));
        when(accountRepository.findByIdForUpdate(destAccount.getId())).thenReturn(Optional.of(destAccount));
        when(transferRepository.saveAndFlush(any(Transfer.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(transferRepository.save(any(Transfer.class))).thenAnswer(invocation -> invocation.getArgument(0));

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("300.0000"),
                "INR"
        );

        TransferResponse response = transferService.executeTransfer(alice.getEmail(), idempotencyKey, request);

        // Verify Transfer
        assertThat(response).isNotNull();
        assertThat(response.getStatus()).isEqualTo(TransferStatus.COMPLETED);
        assertThat(response.getAmount()).isEqualByComparingTo("300.0000");

        // Verify Balances: Source debited 300, Dest credited 300
        assertThat(sourceAccount.getBalance()).isEqualByComparingTo("700.0000");
        assertThat(destAccount.getBalance()).isEqualByComparingTo("500.0000");

        // Verify Double-Entry Ledger Entries (1 DEBIT, 1 CREDIT)
        ArgumentCaptor<LedgerEntry> entryCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository, times(2)).save(entryCaptor.capture());
        List<LedgerEntry> savedEntries = entryCaptor.getAllValues();

        assertThat(savedEntries).hasSize(2);
        assertThat(savedEntries.get(0).getDirection()).isEqualTo(Direction.DEBIT);
        assertThat(savedEntries.get(0).getAmount()).isEqualByComparingTo("300.0000");
        assertThat(savedEntries.get(1).getDirection()).isEqualTo(Direction.CREDIT);
        assertThat(savedEntries.get(1).getAmount()).isEqualByComparingTo("300.0000");
    }

    @Test
    void executeTransfer_whenIdempotencyKeyAlreadyExists_shouldReturnCachedResultWithoutExecuting() {
        Transfer existing = new Transfer(
                UUID.randomUUID(),
                idempotencyKey,
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR"
        );
        existing.markCompleted();

        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.of(existing));

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR"
        );

        TransferResponse response = transferService.executeTransfer(alice.getEmail(), idempotencyKey, request);

        assertThat(response.getId()).isEqualTo(existing.getId());
        verify(accountRepository, never()).findByIdForUpdate(any());
        verify(ledgerEntryRepository, never()).save(any());
    }

    @Test
    void executeTransfer_whenSelfTransfer_shouldThrowException() {
        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                sourceAccount.getId(),
                new BigDecimal("50.0000"),
                "INR"
        );

        assertThatThrownBy(() -> transferService.executeTransfer(alice.getEmail(), idempotencyKey, request))
                .isInstanceOf(SelfTransferNotAllowedException.class);
    }

    @Test
    void executeTransfer_whenInsufficientBalance_shouldThrowException() {
        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.empty());
        when(userRepository.findByEmail(alice.getEmail())).thenReturn(Optional.of(alice));
        when(accountRepository.findByIdForUpdate(sourceAccount.getId())).thenReturn(Optional.of(sourceAccount));
        when(accountRepository.findByIdForUpdate(destAccount.getId())).thenReturn(Optional.of(destAccount));

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("5000.0000"), // Alice only has 1000
                "INR"
        );

        assertThatThrownBy(() -> transferService.executeTransfer(alice.getEmail(), idempotencyKey, request))
                .isInstanceOf(InsufficientFundsException.class)
                .hasMessageContaining("Insufficient funds");

        verify(ledgerEntryRepository, never()).save(any());
    }

    @Test
    void executeTransfer_whenCurrencyMismatch_shouldThrowException() {
        destAccount.setCurrency("USD");

        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.empty());
        when(userRepository.findByEmail(alice.getEmail())).thenReturn(Optional.of(alice));
        when(accountRepository.findByIdForUpdate(sourceAccount.getId())).thenReturn(Optional.of(sourceAccount));
        when(accountRepository.findByIdForUpdate(destAccount.getId())).thenReturn(Optional.of(destAccount));

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR"
        );

        assertThatThrownBy(() -> transferService.executeTransfer(alice.getEmail(), idempotencyKey, request))
                .isInstanceOf(CurrencyMismatchException.class);
    }

    @Test
    void executeTransfer_whenSourceAccountFrozen_shouldThrowException() {
        sourceAccount.setFrozen(true);

        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.empty());
        when(userRepository.findByEmail(alice.getEmail())).thenReturn(Optional.of(alice));
        when(accountRepository.findByIdForUpdate(sourceAccount.getId())).thenReturn(Optional.of(sourceAccount));
        when(accountRepository.findByIdForUpdate(destAccount.getId())).thenReturn(Optional.of(destAccount));

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR"
        );

        assertThatThrownBy(() -> transferService.executeTransfer(alice.getEmail(), idempotencyKey, request))
                .isInstanceOf(AccountFrozenException.class)
                .hasMessageContaining("Source account is frozen");
    }

    @Test
    void executeTransfer_whenCallerDoesNotOwnSourceAccount_shouldThrowForbidden() {
        // Bob attempts to debit Alice's account
        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.empty());
        when(userRepository.findByEmail(bob.getEmail())).thenReturn(Optional.of(bob));
        when(accountRepository.findByIdForUpdate(sourceAccount.getId())).thenReturn(Optional.of(sourceAccount));
        when(accountRepository.findByIdForUpdate(destAccount.getId())).thenReturn(Optional.of(destAccount));

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR"
        );

        assertThatThrownBy(() -> transferService.executeTransfer(bob.getEmail(), idempotencyKey, request))
                .isInstanceOf(UnauthorizedAccountAccessException.class)
                .hasMessageContaining("do not have permission to debit");
    }

    @Test
    void executeTransfer_whenResponseCachedInRedis_shouldReturnCachedImmediately() {
        com.mint.transfer.dto.TransferResponse cached = new com.mint.transfer.dto.TransferResponse(
                UUID.randomUUID(),
                idempotencyKey,
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR",
                TransferStatus.COMPLETED,
                null,
                java.time.Instant.now(),
                java.time.Instant.now()
        );

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR"
        );
        when(idempotencyService.getCachedResponse(idempotencyKey))
                .thenReturn(Optional.of(new IdempotencyService.CachedResult(RequestHasher.hash(request), cached)));

        com.mint.transfer.dto.TransferResponse response = transferService.executeTransfer(alice.getEmail(), idempotencyKey, request);

        assertThat(response).isNotNull();
        assertThat(response.getIdempotencyKey()).isEqualTo(idempotencyKey);
        // Verify database locks and queries were completely bypassed
        verifyNoInteractions(accountRepository, transferRepository, transactionManager);
    }

    @Test
    void executeTransfer_whenCachedKeyReusedWithDifferentPayload_shouldThrowConflict() {
        TransferRequest original = new TransferRequest(sourceAccount.getId(), destAccount.getId(), new BigDecimal("100"), "INR");
        TransferRequest changed = new TransferRequest(sourceAccount.getId(), destAccount.getId(), new BigDecimal("101"), "INR");
        when(idempotencyService.getCachedResponse(idempotencyKey))
                .thenReturn(Optional.of(new IdempotencyService.CachedResult(RequestHasher.hash(original), null)));

        assertThatThrownBy(() -> transferService.executeTransfer(alice.getEmail(), idempotencyKey, changed))
                .isInstanceOf(IdempotencyKeyReuseException.class);
        verifyNoInteractions(transactionManager);
    }

    @Test
    void executeTransfer_whenStoredKeyReusedWithDifferentPayload_shouldThrowConflictAndReleaseLock() {
        TransferRequest original = new TransferRequest(sourceAccount.getId(), destAccount.getId(), new BigDecimal("100"), "INR");
        TransferRequest changed = new TransferRequest(sourceAccount.getId(), destAccount.getId(), new BigDecimal("100"), "USD");
        Transfer existing = new Transfer(UUID.randomUUID(), idempotencyKey, sourceAccount.getId(), destAccount.getId(), new BigDecimal("100"), "INR");
        existing.setRequestHash(RequestHasher.hash(original));
        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> transferService.executeTransfer(alice.getEmail(), idempotencyKey, changed))
                .isInstanceOf(IdempotencyKeyReuseException.class);
        verify(idempotencyService).releaseLock(idempotencyKey);
        verify(ledgerEntryRepository, never()).save(any());
    }

    @Test
    void executeTransfer_whenIdempotencyKeyRaceLostAtInsert_shouldReplayCommittedTransfer() {
        TransferRequest request = new TransferRequest(sourceAccount.getId(), destAccount.getId(), new BigDecimal("100.0000"), "INR");
        Transfer winner = new Transfer(UUID.randomUUID(), idempotencyKey, sourceAccount.getId(), destAccount.getId(), new BigDecimal("100.0000"), "INR");
        winner.setRequestHash(RequestHasher.hash(request));
        winner.markCompleted();
        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.empty(), Optional.of(winner));
        when(userRepository.findByEmail(alice.getEmail())).thenReturn(Optional.of(alice));
        when(accountRepository.findByIdForUpdate(sourceAccount.getId())).thenReturn(Optional.of(sourceAccount));
        when(accountRepository.findByIdForUpdate(destAccount.getId())).thenReturn(Optional.of(destAccount));
        when(transferRepository.saveAndFlush(any(Transfer.class))).thenThrow(new DataIntegrityViolationException("uq_transfers_idempotency_key"));

        TransferResponse response = transferService.executeTransfer(alice.getEmail(), idempotencyKey, request);

        assertThat(response.getId()).isEqualTo(winner.getId());
        assertThat(sourceAccount.getBalance()).isEqualByComparingTo("1000.0000");
        verify(ledgerEntryRepository, never()).save(any());
    }

    @Test
    void executeTransfer_whenLockAcquisitionFails_shouldThrowConcurrentRequestException() {
        when(idempotencyService.acquireLock(eq(idempotencyKey), any())).thenReturn(false);

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR"
        );

        assertThatThrownBy(() -> transferService.executeTransfer(alice.getEmail(), idempotencyKey, request))
                .isInstanceOf(com.mint.common.exception.ConcurrentRequestException.class)
                .hasMessageContaining("currently in progress");
    }

    @Test
    void executeTransfer_shouldUpdateRedisOnlyAfterCommit() {
        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.empty());
        when(userRepository.findByEmail(alice.getEmail())).thenReturn(Optional.of(alice));
        when(accountRepository.findByIdForUpdate(sourceAccount.getId())).thenReturn(Optional.of(sourceAccount));
        when(accountRepository.findByIdForUpdate(destAccount.getId())).thenReturn(Optional.of(destAccount));
        when(transferRepository.saveAndFlush(any(Transfer.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(transferRepository.save(any(Transfer.class))).thenAnswer(invocation -> invocation.getArgument(0));

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR"
        );

        transferService.executeTransfer(alice.getEmail(), idempotencyKey, request);

        InOrder inOrder = inOrder(transactionManager, idempotencyService, accountCacheService);
        inOrder.verify(transactionManager).commit(any());
        inOrder.verify(idempotencyService).cacheResponseAndReleaseLock(eq(idempotencyKey), eq(RequestHasher.hash(request)), any(), any());
        inOrder.verify(accountCacheService).evictAll(List.of(sourceAccount.getId(), destAccount.getId()));
    }

    @Test
    void executeTransfer_whenCommitFails_shouldReleaseLockWithoutCaching() {
        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.empty());
        when(userRepository.findByEmail(alice.getEmail())).thenReturn(Optional.of(alice));
        when(accountRepository.findByIdForUpdate(sourceAccount.getId())).thenReturn(Optional.of(sourceAccount));
        when(accountRepository.findByIdForUpdate(destAccount.getId())).thenReturn(Optional.of(destAccount));
        when(transferRepository.saveAndFlush(any(Transfer.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(transferRepository.save(any(Transfer.class))).thenAnswer(invocation -> invocation.getArgument(0));
        doThrow(new TransactionSystemException("commit failed")).when(transactionManager).commit(any());

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR"
        );

        assertThatThrownBy(() -> transferService.executeTransfer(alice.getEmail(), idempotencyKey, request))
                .isInstanceOf(TransactionSystemException.class);

        verify(idempotencyService, never()).cacheResponseAndReleaseLock(any(), any(), any(), any());
        verify(accountCacheService, never()).evictAll(any());
        verify(idempotencyService, times(1)).releaseLock(idempotencyKey);
    }

    @Test
    void executeTransfer_whenAdminDebitsSomeoneElsesAccount_shouldThrowForbidden() {
        // Least privilege: ROLE_ADMIN can read other accounts but cannot spend from them
        User admin = new User(UUID.randomUUID(), "admin@mint.internal", "hashed", "Support Admin", "ROLE_ADMIN");
        when(transferRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.empty());
        when(userRepository.findByEmail(admin.getEmail())).thenReturn(Optional.of(admin));
        when(accountRepository.findByIdForUpdate(sourceAccount.getId())).thenReturn(Optional.of(sourceAccount));
        when(accountRepository.findByIdForUpdate(destAccount.getId())).thenReturn(Optional.of(destAccount));

        TransferRequest request = new TransferRequest(
                sourceAccount.getId(),
                destAccount.getId(),
                new BigDecimal("100.0000"),
                "INR"
        );

        assertThatThrownBy(() -> transferService.executeTransfer(admin.getEmail(), idempotencyKey, request))
                .isInstanceOf(UnauthorizedAccountAccessException.class)
                .hasMessageContaining("do not have permission to debit");
        verify(ledgerEntryRepository, never()).save(any());
    }
}
