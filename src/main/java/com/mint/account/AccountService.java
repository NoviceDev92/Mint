package com.mint.account;

import com.mint.common.SecurityAuditLog;
import com.mint.account.dto.AccountResponse;
import com.mint.account.dto.CreateAccountRequest;
import com.mint.auth.User;
import com.mint.auth.UserRepository;
import com.mint.common.exception.ResourceNotFoundException;
import com.mint.common.exception.UnauthorizedAccountAccessException;
import com.mint.ledger.LedgerEntryRepository;
import com.mint.ledger.dto.LedgerEntryResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Service managing user wallets and financial accounts.
 */
@Service
public class AccountService {

    private final AccountRepository accountRepository;
    private final UserRepository userRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final AccountCacheService accountCacheService;

    private final SecurityAuditLog auditLog;

    public AccountService(AccountRepository accountRepository,
                          UserRepository userRepository,
                          LedgerEntryRepository ledgerEntryRepository,
                          AccountCacheService accountCacheService,
                          SecurityAuditLog auditLog) {
        this.auditLog = auditLog;
        this.accountRepository = accountRepository;
        this.userRepository = userRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
        this.accountCacheService = accountCacheService;
    }

    /**
     * Creates a new account for the authenticated user.
     */
    @Transactional
    public AccountResponse createAccount(String userEmail, CreateAccountRequest request) {
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userEmail));

        BigDecimal initialBalance = request.getInitialDeposit() != null
                ? request.getInitialDeposit()
                : BigDecimal.ZERO;

        Account account = new Account(
                UUID.randomUUID(),
                user.getId(),
                user.getFullName(),
                request.getCurrency().toUpperCase(),
                initialBalance
        );

        Account saved = accountRepository.save(account);
        return AccountResponse.fromEntity(saved);
    }

    /**
     * Retrieves account details by ID using Redis read-through caching.
     * Validates that the caller owns the account.
     */
    @Transactional(readOnly = true)
    public AccountResponse getAccountById(UUID accountId, String userEmail) {
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userEmail));

        // 1. Try Redis cache-aside first
        Optional<AccountResponse> cached = accountCacheService.getCachedAccount(accountId);
        if (cached.isPresent()) {
            AccountResponse response = cached.get();
            authorizeRead(response.getUserId(), user, accountId);
            return response;
        }

        // 2. Cache miss: load from PostgreSQL
        Account account = accountRepository.findById(accountId)
                .orElseThrow(() -> new ResourceNotFoundException("Account not found with ID: " + accountId));

        validateOwnership(account, userEmail);

        AccountResponse response = AccountResponse.fromEntity(account);
        accountCacheService.cacheAccount(response);
        return response;
    }

    /**
     * Evicts cached balances for accounts after balance mutations.
     */
    public void evictAccountsCache(List<UUID> accountIds) {
        accountCacheService.evictAll(accountIds);
    }

    /**
     * Retrieves all accounts owned by the authenticated user.
     */
    @Transactional(readOnly = true)
    public List<AccountResponse> getMyAccounts(String userEmail) {
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userEmail));

        return accountRepository.findByUserId(user.getId())
                .stream()
                .map(AccountResponse::fromEntity)
                .toList();
    }

    /**
     * Returns paginated ledger entries (statement lines) for an account.
     */
    @Transactional(readOnly = true)
    public Page<LedgerEntryResponse> getAccountEntries(UUID accountId, String userEmail, Pageable pageable) {
        Account account = accountRepository.findById(accountId)
                .orElseThrow(() -> new ResourceNotFoundException("Account not found with ID: " + accountId));

        validateOwnership(account, userEmail);

        return ledgerEntryRepository.findByAccountId(accountId, pageable)
                .map(LedgerEntryResponse::fromEntity);
    }

    private void validateOwnership(Account account, String userEmail) {
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userEmail));

        authorizeRead(account.getUserId(), user, account.getId());
    }

    /**
     * Read access: the owner, or an admin doing support work. Admin reads of someone else's account are
     * written to the security audit log so they can be reviewed. (Moving money is owner-only; see
     * TransferService.)
     */
    private void authorizeRead(UUID ownerId, User user, UUID accountId) {
        if (ownerId.equals(user.getId())) {
            return;
        }
        if (!"ROLE_ADMIN".equals(user.getRole())) {
            throw new UnauthorizedAccountAccessException("You do not have permission to view or manage this account");
        }
        auditLog.event("ADMIN_CROSS_ACCOUNT_READ", Map.of(
                "adminId", user.getId(), "resource", "account", "accountId", accountId));
    }
}
