import React, { useEffect, useState, useCallback, useMemo } from 'react';
import type {
  AccountResponse,
  ApiErrorResponse,
  AuthResponse,
  Currency,
  HttpTrace,
  LedgerEntryResponse,
  PageableResponse,
  TransferResponse,
} from './types';
import { getStoredSession, mintApi, onHttpTrace, setStoredSession } from './api';
import { MintMonogramLogo } from './components/MintMonogramLogo';
import { LogoConceptsModal } from './components/LogoConceptsModal';

const CURRENCIES: Currency[] = ['USD', 'INR', 'EUR', 'GBP'];

function formatCurrency(amount: number, currency: string = 'USD'): string {
  try {
    return new Intl.NumberFormat(currency === 'INR' ? 'en-IN' : 'en-US', {
      style: 'currency',
      currency,
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(amount);
  } catch {
    return `${currency} ${Number(amount).toFixed(2)}`;
  }
}

function splitAmount(amount: number): { whole: string; cents: string } {
  const formatted = amount.toLocaleString('en-US', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  });
  const [whole, cents] = formatted.split('.');
  return { whole, cents: cents || '00' };
}

export default function App() {
  const [session, setSession] = useState<AuthResponse | null>(() => getStoredSession());

  // Auth form state (when unauthenticated)
  const [authMode, setAuthMode] = useState<'login' | 'register'>('login');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [fullName, setFullName] = useState('');
  const [authError, setAuthError] = useState<ApiErrorResponse | null>(null);
  const [isSubmittingAuth, setIsSubmittingAuth] = useState(false);

  // Logo concepts modal
  const [showLogoModal, setShowLogoModal] = useState<boolean>(false);

  // Accounts & Ledger State
  const [accounts, setAccounts] = useState<AccountResponse[]>([]);
  const [selectedAccountId, setSelectedAccountId] = useState<string>('');
  const [ledgerPage, setLedgerPage] = useState<PageableResponse<LedgerEntryResponse> | null>(null);
  const [pageNumber, setPageNumber] = useState(0);
  const [isLoadingAccounts, setIsLoadingAccounts] = useState(false);

  // Create Wallet Modal
  const [showWalletModal, setShowWalletModal] = useState(false);
  const [newCurrency, setNewCurrency] = useState<Currency>('USD');
  const [initialDeposit, setInitialDeposit] = useState('1000.00');

  // Transfer Console State
  const [sourceId, setSourceId] = useState('');
  const [destinationId, setDestinationId] = useState('');
  const [transferAmount, setTransferAmount] = useState('100.00');
  const [idempotencyKey, setIdempotencyKey] = useState<string>(() => crypto.randomUUID());
  const [lastTransfer, setLastTransfer] = useState<TransferResponse | null>(null);
  const [transferError, setTransferError] = useState<ApiErrorResponse | null>(null);
  const [isSubmittingTransfer, setIsSubmittingTransfer] = useState(false);

  // Telemetry & Inspector
  const [lastTrace, setLastTrace] = useState<HttpTrace | null>(null);
  const [inspectedTransfer, setInspectedTransfer] = useState<TransferResponse | null>(null);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [tokenRefreshNotice, setTokenRefreshNotice] = useState<string | null>(null);

  useEffect(() => {
    onHttpTrace((trace) => setLastTrace(trace));
  }, []);

  const loadAccounts = useCallback(async () => {
    if (!session) return;
    setIsLoadingAccounts(true);
    try {
      const list = await mintApi.getMyAccounts();
      setAccounts(list);
      if (list.length > 0) {
        setSelectedAccountId((current) => {
          if (current && list.some((a) => a.id === current)) return current;
          return list[0].id;
        });
        setSourceId((current) => {
          if (current && list.some((a) => a.id === current)) return current;
          return list[0].id;
        });
      }
    } catch (err) {
      const apiErr = err as ApiErrorResponse;
      if (apiErr.status === 401) {
        setSession(null);
      }
    } finally {
      setIsLoadingAccounts(false);
    }
  }, [session]);

  const loadLedgerEntries = useCallback(async (accId: string, page: number) => {
    if (!accId) return;
    try {
      const res = await mintApi.getLedgerEntries(accId, page, 10);
      setLedgerPage(res);
    } catch (err) {
      console.error('Failed to load ledger entries:', err);
    }
  }, []);

  useEffect(() => {
    if (session) {
      void loadAccounts();
    }
  }, [session, loadAccounts]);

  useEffect(() => {
    if (selectedAccountId) {
      void loadLedgerEntries(selectedAccountId, pageNumber);
    }
  }, [selectedAccountId, pageNumber, loadLedgerEntries]);

  const copyUuid = (uuid: string) => {
    navigator.clipboard.writeText(uuid);
    setCopiedId(uuid);
    setTimeout(() => setCopiedId(null), 1200);
  };

  // -------------------- AUTH HANDLERS --------------------
  const handleAuthSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setAuthError(null);
    setIsSubmittingAuth(true);
    try {
      const res =
        authMode === 'login'
          ? await mintApi.login({ email, password })
          : await mintApi.register({ email, password, fullName });
      setStoredSession(res);
      setSession(res);
    } catch (err) {
      setAuthError(err as ApiErrorResponse);
    } finally {
      setIsSubmittingAuth(false);
    }
  };

  const handleLogout = () => {
    void mintApi.logout();
    setStoredSession(null);
    setSession(null);
    setAccounts([]);
    setSelectedAccountId('');
    setLedgerPage(null);
    setLastTransfer(null);
    setAuthError(null);
  };

  const handleManualTokenRefresh = async () => {
    try {
      setTokenRefreshNotice('Rotating refresh token via POST /api/v1/auth/refresh...');
      const updated = await mintApi.manualRefresh();
      setSession(updated);
      setTokenRefreshNotice(`Successfully rotated! New token expires in ${updated.expiresIn}s`);
      setTimeout(() => setTokenRefreshNotice(null), 3000);
    } catch {
      handleLogout();
    }
  };

  // -------------------- WALLET CREATION --------------------
  const handleCreateWallet = async (e: React.FormEvent) => {
    e.preventDefault();
    try {
      const deposit = parseFloat(initialDeposit);
      const created = await mintApi.createAccount({
        currency: newCurrency,
        initialDeposit: isNaN(deposit) ? 0 : deposit,
      });
      setShowWalletModal(false);
      await loadAccounts();
      setSelectedAccountId(created.id);
      if (!sourceId) setSourceId(created.id);
    } catch (err) {
      alert((err as ApiErrorResponse).message || 'Failed to initialize account');
    }
  };

  // -------------------- TRANSFER EXECUTION --------------------
  const executeTransferCall = async (keyToUse: string) => {
    setIsSubmittingTransfer(true);
    setTransferError(null);
    const sourceAcc = accounts.find((a) => a.id === sourceId);
    const currency = sourceAcc?.currency || 'USD';

    try {
      const res = await mintApi.createTransfer(
        {
          sourceAccountId: sourceId,
          destinationAccountId: destinationId.trim(),
          amount: parseFloat(transferAmount),
          currency,
        },
        keyToUse
      );
      setLastTransfer(res);
      await loadAccounts();
      if (selectedAccountId) {
        await loadLedgerEntries(selectedAccountId, pageNumber);
      }
    } catch (err) {
      setTransferError(err as ApiErrorResponse);
    } finally {
      setIsSubmittingTransfer(false);
    }
  };

  const handleInspectTransfer = async (transferId: string) => {
    try {
      const tx = await mintApi.getTransferById(transferId);
      setInspectedTransfer(tx);
    } catch (err) {
      alert((err as ApiErrorResponse).message || 'Could not fetch transfer details');
    }
  };

  // Total balance calculation
  const totalBalance = useMemo(() => {
    return accounts.reduce((acc, curr) => acc + (curr.balance || 0), 0);
  }, [accounts]);

  const { whole: balanceWhole, cents: balanceCents } = splitAmount(totalBalance);
  const selectedAccount = accounts.find((a) => a.id === selectedAccountId);

  // =========================================================================
  // VIEW 1: UNAUTHENTICATED USER (LOGIN / REGISTER VIEW)
  // =========================================================================
  if (!session) {
    return (
      <div className="min-h-screen bg-[#f7f9f7] text-[#0f172a] font-sohne flex flex-col justify-center items-center p-4 antialiased selection:bg-[#a7f3d0] selection:text-[#064e3b]">
        {/* Auth Box */}
        <div className="w-full max-w-md bg-white border border-neutral-200/90 rounded-3xl p-7 sm:p-9 shadow-xl relative overflow-hidden">
          
          {/* Top Brand Header with Logo Concept 1 */}
          <div className="flex items-center justify-between border-b border-neutral-100 pb-5 mb-6">
            <div className="flex items-center gap-3">
              <MintMonogramLogo size={42} />
              <div>
                <h1 className="text-xl font-bold tracking-tight text-neutral-900 leading-tight">
                  Mint
                </h1>
                <p className="text-xs text-neutral-500 font-medium">
                  Double-Entry Ledger Engine
                </p>
              </div>
            </div>

            <button
              type="button"
              onClick={() => setShowLogoModal(true)}
              className="text-[11px] font-semibold text-emerald-800 bg-emerald-50 hover:bg-emerald-100 border border-emerald-200 px-3 py-1 rounded-full transition-colors cursor-pointer"
              title="View 6 Logo Concepts for Mint (Concept 1 Selected)"
            >
              Logo Concept 1
            </button>
          </div>

          {/* Engine Badges */}
          <div className="flex items-center gap-2 mb-5">
            <span className="text-[11px] font-mono bg-neutral-100 border border-neutral-200 text-neutral-700 px-2 py-0.5 rounded-md">
              Spring Boot 3.3
            </span>
            <span className="text-[11px] font-mono bg-emerald-50 border border-emerald-200 text-emerald-800 px-2 py-0.5 rounded-md">
              ACID Compliant
            </span>
            <span className="text-[11px] font-mono bg-neutral-100 border border-neutral-200 text-neutral-600 px-2 py-0.5 rounded-md">
              v1 API
            </span>
          </div>

          {/* Auth Mode Switcher */}
          <div className="flex bg-neutral-100 p-1 rounded-full mb-5 text-xs font-semibold">
            <button
              type="button"
              onClick={() => {
                setAuthMode('login');
                setAuthError(null);
              }}
              className={`flex-1 py-2 rounded-full transition-all cursor-pointer ${
                authMode === 'login'
                  ? 'bg-white text-neutral-900 shadow-xs'
                  : 'text-neutral-500 hover:text-neutral-900'
              }`}
            >
              Sign In
            </button>
            <button
              type="button"
              onClick={() => {
                setAuthMode('register');
                setAuthError(null);
              }}
              className={`flex-1 py-2 rounded-full transition-all cursor-pointer ${
                authMode === 'register'
                  ? 'bg-white text-neutral-900 shadow-xs'
                  : 'text-neutral-500 hover:text-neutral-900'
              }`}
            >
              Register User
            </button>
          </div>

          {/* Structured Domain or Network Error Display */}
          {authError && (
            <div className="mb-5 p-3.5 bg-rose-50 border border-rose-200 text-xs rounded-2xl text-rose-900">
              <div className="font-semibold flex items-center justify-between">
                <span>
                  [{authError.status}] {authError.code}
                </span>
                <span className="font-mono text-[10px] text-rose-600">{authError.error}</span>
              </div>
              <div className="mt-1 text-rose-700 leading-relaxed font-sans">{authError.message}</div>
              {authError.code === 'BACKEND_OFFLINE' && (
                <div className="mt-2.5 pt-2 border-t border-rose-200/80 text-[11px] font-mono text-neutral-700">
                  Tip: Start the backend server in repository root:
                  <div className="mt-1 bg-white/90 p-1.5 rounded-md border border-rose-200 text-neutral-900 font-bold">
                    ./mvnw spring-boot:run
                  </div>
                </div>
              )}
            </div>
          )}

          {/* Auth Form */}
          <form onSubmit={handleAuthSubmit} className="space-y-3.5 text-xs">
            {authMode === 'register' && (
              <div>
                <label className="block text-neutral-700 mb-1 font-semibold">Full Name</label>
                <input
                  type="text"
                  required
                  value={fullName}
                  onChange={(e) => setFullName(e.target.value)}
                  placeholder="Alex Taylor"
                  className="w-full border border-neutral-300 px-3 py-2 rounded-xl text-neutral-900 focus:outline-none focus:border-emerald-600 focus:ring-2 focus:ring-emerald-500/20 transition-all"
                />
              </div>
            )}

            <div>
              <label className="block text-neutral-700 mb-1 font-semibold">Email Address</label>
              <input
                type="email"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="engineer@mint.local"
                className="w-full border border-neutral-300 px-3 py-2 rounded-xl text-neutral-900 focus:outline-none focus:border-emerald-600 focus:ring-2 focus:ring-emerald-500/20 transition-all"
              />
            </div>

            <div>
              <label className="block text-neutral-700 mb-1 font-semibold">
                Password {authMode === 'register' && '(min 8 chars)'}
              </label>
              <input
                type="password"
                required
                minLength={8}
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="••••••••"
                className="w-full border border-neutral-300 px-3 py-2 rounded-xl text-neutral-900 focus:outline-none focus:border-emerald-600 focus:ring-2 focus:ring-emerald-500/20 transition-all"
              />
            </div>

            <button
              type="submit"
              disabled={isSubmittingAuth}
              className="w-full mt-2 bg-[#141b16] hover:bg-black text-white font-medium py-3 rounded-full transition-transform active:scale-[0.98] disabled:opacity-50 cursor-pointer shadow-xs flex items-center justify-center gap-2"
            >
              {isSubmittingAuth ? (
                <span>Connecting to Engine...</span>
              ) : (
                <>
                  <span>{authMode === 'login' ? 'Sign In to Mint' : 'Create Mint Account'}</span>
                  <span className="text-[10px] font-mono text-emerald-400 bg-neutral-800 px-1.5 py-0.5 rounded">
                    {authMode === 'login' ? 'POST /auth/login' : 'POST /auth/register'}
                  </span>
                </>
              )}
            </button>
          </form>

          {/* Quick Pre-fill / Testing Helper */}
          <div className="mt-6 pt-4 border-t border-neutral-100 flex items-center justify-between text-[11px] text-neutral-500">
            <span>Development Quick-fill:</span>
            <button
              type="button"
              onClick={() => {
                setEmail('engineer@mint.local');
                setPassword('Password123!');
                if (authMode === 'register') setFullName('Alice Engineer');
              }}
              className="text-emerald-700 hover:text-emerald-900 font-semibold underline cursor-pointer"
            >
              Fill Sample Credentials
            </button>
          </div>
        </div>

        {/* 6 Logo Concepts Modal */}
        <LogoConceptsModal
          isOpen={showLogoModal}
          onClose={() => setShowLogoModal(false)}
        />
      </div>
    );
  }

  // =========================================================================
  // VIEW 2: AUTHENTICATED USER (BACKEND FUNCTIONALITY CONSOLE)
  // =========================================================================
  return (
    <div className="min-h-screen bg-[#f7f9f7] text-[#0f172a] font-sohne antialiased selection:bg-[#a7f3d0] selection:text-[#064e3b]">
      
      {/* TOP HEADER: Branding & Session Control */}
      <header className="bg-white border-b border-neutral-200/80 px-6 py-3 sticky top-0 z-30 flex flex-wrap items-center justify-between gap-4">
        <div className="flex items-center gap-3">
          <button
            type="button"
            onClick={() => setShowLogoModal(true)}
            className="flex items-center gap-2.5 cursor-pointer group focus:outline-none"
            title="Concept 1: The Mint Monogram (Click to view all 6 logo concepts)"
          >
            <MintMonogramLogo size={36} />
            <div className="text-left">
              <div className="text-lg font-bold tracking-tight text-neutral-900 group-hover:text-emerald-700 transition-colors flex items-center gap-1.5">
                <span>Mint</span>
                <span className="text-[10px] font-mono px-1.5 py-0.5 bg-neutral-100 border border-neutral-200 text-neutral-600 rounded">
                  Ledger Console
                </span>
              </div>
            </div>
          </button>
        </div>

        {/* User Session Chip & Engine Controls */}
        <div className="flex items-center gap-2.5 flex-wrap">
          <div className="flex items-center gap-2 bg-neutral-50 border border-neutral-200 px-3 py-1 rounded-full text-xs">
            <span className="w-2 h-2 rounded-full bg-emerald-500 animate-pulse" />
            <span className="font-semibold text-neutral-900">{session.user.fullName}</span>
            <span className="text-neutral-400">•</span>
            <span className="text-neutral-600 font-mono text-[11px]">{session.user.email}</span>
            <span className="text-[10px] font-mono bg-[#141b16] text-white px-1.5 py-0.5 rounded font-bold">
              {session.user.role}
            </span>
          </div>

          <button
            onClick={() => setShowLogoModal(true)}
            className="text-xs font-medium text-emerald-800 bg-emerald-50 hover:bg-emerald-100 border border-emerald-200 px-3 py-1.5 rounded-full transition-colors cursor-pointer"
          >
            🎨 Logo Concepts
          </button>

          <button
            onClick={handleManualTokenRefresh}
            title="Rotates single-use refreshToken via POST /api/v1/auth/refresh"
            className="text-xs font-mono border border-neutral-300 bg-white px-3 py-1.5 rounded-full hover:bg-neutral-50 text-neutral-700 transition-colors cursor-pointer"
          >
            ↻ Rotate Token
          </button>

          <button
            onClick={() => void loadAccounts()}
            disabled={isLoadingAccounts}
            className="text-xs font-mono border border-neutral-300 bg-white px-3 py-1.5 rounded-full hover:bg-neutral-50 text-neutral-700 transition-colors cursor-pointer disabled:opacity-50"
          >
            {isLoadingAccounts ? 'Syncing...' : 'Sync State'}
          </button>

          <button
            onClick={handleLogout}
            className="text-xs font-mono border border-rose-200 bg-white px-3 py-1.5 rounded-full hover:bg-rose-50 text-rose-700 transition-colors cursor-pointer"
          >
            Sign Out
          </button>
        </div>
      </header>

      {/* Token Notice Banner */}
      {tokenRefreshNotice && (
        <div className="bg-emerald-600 text-white text-xs py-1.5 px-6 text-center font-medium shadow-xs">
          {tokenRefreshNotice}
        </div>
      )}

      {/* MAIN CONSOLE WORKSPACE */}
      <main className="max-w-7xl mx-auto p-5 sm:p-7 space-y-7">
        
        {/* 1. WALLETS & ACCOUNTS OVERVIEW (GET /api/v1/accounts) */}
        <section className="space-y-3">
          <div className="flex items-center justify-between">
            <div>
              <div className="text-xs font-bold uppercase tracking-wider text-neutral-500">
                Wallets &amp; Accounts ({accounts.length})
              </div>
              <div className="flex items-baseline tracking-tight mt-1">
                <span className="text-2xl font-bold text-neutral-900 mr-1">$</span>
                <span className="text-4xl font-bold text-neutral-900 tracking-tight">
                  {balanceWhole}
                </span>
                <span className="text-4xl font-bold text-neutral-400">
                  .{balanceCents}
                </span>
                <span className="text-xs text-neutral-500 font-medium ml-3">
                  Combined Total Balance across all currencies
                </span>
              </div>
            </div>

            <button
              onClick={() => setShowWalletModal(true)}
              className="bg-[#141b16] hover:bg-black text-white px-4 py-2 rounded-full font-medium text-xs flex items-center gap-1.5 shadow-xs transition-transform active:scale-[0.98] cursor-pointer"
            >
              <span className="text-base font-light">+</span>
              <span>New Account</span>
            </button>
          </div>

          {/* Cards Grid */}
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3.5">
            {accounts.map((acc) => {
              const isSelected = acc.id === selectedAccountId;
              return (
                <div
                  key={acc.id}
                  onClick={() => {
                    setSelectedAccountId(acc.id);
                    setSourceId(acc.id);
                    setPageNumber(0);
                  }}
                  className={`bg-white border rounded-2xl p-4.5 cursor-pointer transition-all shadow-2xs ${
                    isSelected
                      ? 'border-emerald-500 ring-2 ring-emerald-500/20 shadow-xs'
                      : 'border-neutral-200/90 hover:border-neutral-300'
                  }`}
                >
                  <div className="flex items-center justify-between mb-2">
                    <span className="text-xs font-mono font-bold px-2 py-0.5 rounded-md bg-neutral-100 border border-neutral-200 text-neutral-800">
                      {acc.currency}
                    </span>
                    {acc.frozen ? (
                      <span className="text-[10px] font-mono px-2 py-0.5 rounded-full bg-rose-50 text-rose-700 border border-rose-200 font-bold">
                        FROZEN
                      </span>
                    ) : (
                      <span className="text-[10px] font-mono px-2 py-0.5 rounded-full bg-emerald-50 text-emerald-800 border border-emerald-200 font-bold">
                        ACTIVE
                      </span>
                    )}
                  </div>

                  <div className="text-xl font-bold tracking-tight text-neutral-900 my-1.5">
                    {formatCurrency(acc.balance, acc.currency)}
                  </div>

                  <div className="pt-2 border-t border-neutral-100 flex items-center justify-between text-[11px] font-mono text-neutral-500">
                    <span className="truncate max-w-[140px]" title={acc.id}>
                      {acc.id}
                    </span>
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        copyUuid(acc.id);
                      }}
                      className="text-emerald-700 hover:text-emerald-900 font-semibold underline shrink-0 ml-2"
                    >
                      {copiedId === acc.id ? 'Copied' : 'Copy ID'}
                    </button>
                  </div>
                </div>
              );
            })}

            {accounts.length === 0 && !isLoadingAccounts && (
              <div className="col-span-full bg-white border border-neutral-200/90 rounded-2xl p-8 text-center text-xs text-neutral-500">
                No wallets provisioned for this user yet. Click <strong>+ New Account</strong> to initialize your first ledger wallet!
              </div>
            )}
          </div>
        </section>

        {/* 2. TWO-COLUMN MAIN ENGINE: TRANSFER CONSOLE + DOUBLE-ENTRY STATEMENT */}
        <div className="grid grid-cols-12 gap-6">
          
          {/* LEFT COLUMN: TRANSFER CONSOLE & WIRE TRACE */}
          <div className="col-span-12 lg:col-span-5 space-y-4">
            
            {/* Transfer Dispatch Card */}
            <section className="bg-white border border-neutral-200/90 rounded-3xl p-5 shadow-xs">
              <div className="border-b border-neutral-100 pb-3 mb-4 flex items-center justify-between">
                <div>
                  <h2 className="text-sm font-bold text-neutral-900">
                    Transfer Console
                  </h2>
                  <p className="text-[11px] text-neutral-500">
                    Dispatches double-entry transaction to backend
                  </p>
                </div>
                <span className="text-[10px] font-mono bg-neutral-100 border border-neutral-200 px-2 py-0.5 rounded text-neutral-600">
                  POST /api/v1/transfers
                </span>
              </div>

              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  void executeTransferCall(idempotencyKey);
                }}
                className="space-y-3.5 text-xs"
              >
                <div>
                  <label className="block text-neutral-700 mb-1 font-semibold">
                    Source Account
                  </label>
                  <select
                    value={sourceId}
                    onChange={(e) => setSourceId(e.target.value)}
                    required
                    className="w-full font-mono border border-neutral-300 px-3 py-2 rounded-xl bg-white text-neutral-900 focus:outline-none focus:border-emerald-600 focus:ring-2 focus:ring-emerald-500/20"
                  >
                    <option value="" disabled>
                      Select source account...
                    </option>
                    {accounts.map((a) => (
                      <option key={a.id} value={a.id}>
                        [{a.currency}] {formatCurrency(a.balance, a.currency)} — {a.id.slice(0, 10)}...
                      </option>
                    ))}
                  </select>
                </div>

                <div>
                  <div className="flex justify-between items-center mb-1">
                    <label className="text-neutral-700 font-semibold">
                      Destination Account UUID
                    </label>
                    {accounts.length > 1 && (
                      <button
                        type="button"
                        onClick={() => {
                          const other = accounts.find((a) => a.id !== sourceId);
                          if (other) setDestinationId(other.id);
                        }}
                        className="text-[11px] font-mono text-emerald-700 hover:underline font-semibold"
                      >
                        Fill Other Wallet
                      </button>
                    )}
                  </div>
                  <input
                    type="text"
                    required
                    value={destinationId}
                    onChange={(e) => setDestinationId(e.target.value)}
                    placeholder="xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx"
                    className="w-full font-mono border border-neutral-300 px-3 py-2 rounded-xl text-neutral-900 focus:outline-none focus:border-emerald-600 focus:ring-2 focus:ring-emerald-500/20"
                  />
                </div>

                <div>
                  <label className="block text-neutral-700 mb-1 font-semibold">
                    Amount ({accounts.find((a) => a.id === sourceId)?.currency || 'Currency'})
                  </label>
                  <input
                    type="number"
                    step="0.01"
                    min="0.01"
                    required
                    value={transferAmount}
                    onChange={(e) => setTransferAmount(e.target.value)}
                    className="w-full font-mono tabular-nums border border-neutral-300 px-3 py-2 rounded-xl text-neutral-900 focus:outline-none focus:border-emerald-600 focus:ring-2 focus:ring-emerald-500/20"
                  />
                </div>

                {/* Visible Idempotency Key Chip */}
                <div className="p-3 bg-neutral-50 rounded-2xl border border-neutral-200/80">
                  <div className="flex justify-between items-center mb-1 text-[11px]">
                    <span className="font-semibold text-neutral-600">Header: Idempotency-Key</span>
                    <button
                      type="button"
                      onClick={() => setIdempotencyKey(crypto.randomUUID())}
                      className="text-emerald-700 hover:underline font-semibold"
                    >
                      Regenerate UUID
                    </button>
                  </div>
                  <div className="font-mono text-[11px] text-neutral-800 truncate font-semibold">
                    {idempotencyKey}
                  </div>
                </div>

                <div className="pt-1 flex gap-2">
                  <button
                    type="submit"
                    disabled={isSubmittingTransfer || !sourceId}
                    className="flex-1 bg-[#141b16] hover:bg-black text-white font-medium py-3 rounded-full transition-transform active:scale-[0.98] disabled:opacity-50 cursor-pointer shadow-xs"
                  >
                    {isSubmittingTransfer ? 'Executing...' : 'Execute Transfer'}
                  </button>
                  <button
                    type="button"
                    disabled={isSubmittingTransfer || !sourceId}
                    onClick={() => void executeTransferCall(idempotencyKey)}
                    title="Re-sends the exact same payload and Idempotency-Key without rotating it to prove idempotency"
                    className="px-4 bg-white border border-neutral-300 text-neutral-800 font-mono py-3 rounded-full hover:bg-neutral-50 disabled:opacity-50 cursor-pointer"
                  >
                    Simulate Retry
                  </button>
                </div>
              </form>

              {/* Domain Error Display */}
              {transferError && (
                <div className="mt-4 p-3 bg-rose-50 border border-rose-200 font-mono text-xs text-rose-900 rounded-2xl">
                  <div className="flex justify-between font-bold">
                    <span>{transferError.code}</span>
                    <span>HTTP {transferError.status}</span>
                  </div>
                  <div className="mt-1 text-rose-700 font-sans">{transferError.message}</div>
                </div>
              )}

              {/* Last Transfer Receipt */}
              {lastTransfer && !transferError && (
                <div className="mt-4 p-3 bg-emerald-50/70 border border-emerald-200 font-mono text-xs text-emerald-950 rounded-2xl space-y-1">
                  <div className="flex justify-between items-center font-bold">
                    <span className="text-emerald-800">
                      Transfer {lastTransfer.status}
                    </span>
                    <span>
                      {formatCurrency(lastTransfer.amount, lastTransfer.currency)}
                    </span>
                  </div>
                  <div className="text-[11px] text-emerald-700 truncate">
                    TX ID: {lastTransfer.id}
                  </div>
                  <div className="text-[11px] text-emerald-600 truncate">
                    Idempotency: {lastTransfer.idempotencyKey}
                  </div>
                </div>
              )}
            </section>

            {/* Live HTTP Wire Trace Telemetry */}
            {lastTrace && (
              <section className="bg-[#0f1712] text-neutral-100 rounded-3xl p-4.5 font-mono text-xs shadow-md">
                <div className="flex justify-between items-center border-b border-neutral-800 pb-2 mb-2 text-[11px]">
                  <span className="text-emerald-400 font-bold">
                    {lastTrace.method} {lastTrace.path}
                  </span>
                  <span
                    className={
                      lastTrace.status >= 200 && lastTrace.status < 300
                        ? 'text-emerald-400'
                        : 'text-rose-400'
                    }
                  >
                    HTTP {lastTrace.status} &bull; {lastTrace.latencyMs}ms
                  </span>
                </div>
                {lastTrace.idempotencyKey && (
                  <div className="text-[11px] text-neutral-400 mb-2 truncate">
                    Idempotency-Key: {lastTrace.idempotencyKey}
                  </div>
                )}
                <pre className="overflow-x-auto max-h-48 text-[11px] text-neutral-300 leading-relaxed">
                  {JSON.stringify(lastTrace.responseBody, null, 2)}
                </pre>
              </section>
            )}
          </div>

          {/* RIGHT COLUMN: DOUBLE-ENTRY LEDGER STATEMENT */}
          <div className="col-span-12 lg:col-span-7">
            <section className="bg-white border border-neutral-200/90 rounded-3xl shadow-xs overflow-hidden">
              <div className="px-5 py-4 border-b border-neutral-100 flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h2 className="text-sm font-bold text-neutral-900">
                    Double-Entry Ledger Statement
                  </h2>
                  {selectedAccount && (
                    <p className="text-[11px] font-mono text-neutral-500 mt-0.5">
                      Account: {selectedAccount.id} ({selectedAccount.currency})
                    </p>
                  )}
                </div>

                {ledgerPage && (
                  <div className="flex items-center gap-2 text-xs font-mono">
                    <span className="text-neutral-500">
                      Page {ledgerPage.number + 1} of {Math.max(1, ledgerPage.totalPages)} (
                      {ledgerPage.totalElements} entries)
                    </span>
                    <button
                      disabled={ledgerPage.first}
                      onClick={() => setPageNumber((p) => Math.max(0, p - 1))}
                      className="border border-neutral-300 px-2.5 py-1 rounded-md disabled:opacity-40 hover:bg-neutral-50 cursor-pointer"
                    >
                      Prev
                    </button>
                    <button
                      disabled={ledgerPage.last}
                      onClick={() => setPageNumber((p) => p + 1)}
                      className="border border-neutral-300 px-2.5 py-1 rounded-md disabled:opacity-40 hover:bg-neutral-50 cursor-pointer"
                    >
                      Next
                    </button>
                  </div>
                )}
              </div>

              <div className="overflow-x-auto">
                <table className="w-full text-left border-collapse">
                  <thead>
                    <tr className="border-b border-neutral-100 bg-neutral-50/70 text-[11px] font-semibold uppercase tracking-wider text-neutral-500 font-sohne">
                      <th className="py-3 px-4">Direction</th>
                      <th className="py-3 px-4 text-right">Amount</th>
                      <th className="py-3 px-4">Entry ID</th>
                      <th className="py-3 px-4">Linked Transfer ID</th>
                      <th className="py-3 px-4">Timestamp (UTC)</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-neutral-100 font-mono text-xs">
                    {ledgerPage?.content.map((entry) => {
                      const isCredit = entry.direction === 'CREDIT';
                      const curr = selectedAccount?.currency || 'USD';
                      return (
                        <tr key={entry.id} className="hover:bg-neutral-50/80 transition-colors">
                          <td className="py-3 px-4">
                            <span
                              className={`inline-block px-2 py-0.5 text-[10px] font-bold rounded-full border ${
                                isCredit
                                  ? 'bg-emerald-50 text-emerald-800 border-emerald-200'
                                  : 'bg-rose-50 text-rose-800 border-rose-200'
                              }`}
                            >
                              {entry.direction}
                            </span>
                          </td>
                          <td
                            className={`py-3 px-4 text-right tabular-nums font-bold ${
                              isCredit ? 'text-emerald-700' : 'text-neutral-900'
                            }`}
                          >
                            {isCredit ? '+' : '-'}
                            {formatCurrency(entry.amount, curr)}
                          </td>
                          <td className="py-3 px-4 text-neutral-500" title={entry.id}>
                            {entry.id.slice(0, 8)}...
                          </td>
                          <td className="py-3 px-4">
                            <button
                              type="button"
                              onClick={() => void handleInspectTransfer(entry.transferId)}
                              className="text-emerald-700 hover:text-emerald-950 underline font-semibold cursor-pointer"
                              title="Click to inspect Transfer record via GET /api/v1/transfers/{id}"
                            >
                              {entry.transferId.slice(0, 12)}...
                            </button>
                          </td>
                          <td className="py-3 px-4 text-neutral-400 tabular-nums">
                            {new Date(entry.createdAt).toISOString().replace('T', ' ').slice(0, 19)}
                          </td>
                        </tr>
                      );
                    })}

                    {(!ledgerPage || ledgerPage.empty) && (
                      <tr>
                        <td colSpan={5} className="py-12 text-center text-neutral-400 font-sans text-xs">
                          No immutable double-entry ledger entries recorded for this account yet.
                          <br />
                          Execute a transfer above to generate synchronized debit and credit entries.
                        </td>
                      </tr>
                    )}
                  </tbody>
                </table>
              </div>
            </section>
          </div>
        </div>
      </main>

      {/* -------------------- MODALS -------------------- */}

      {/* Modal: Provision New Wallet */}
      {showWalletModal && (
        <div className="fixed inset-0 bg-black/40 backdrop-blur-xs flex items-center justify-center p-4 z-50">
          <div className="bg-white border border-neutral-200 rounded-3xl w-full max-w-sm p-6 shadow-2xl">
            <div className="flex justify-between items-center border-b border-neutral-100 pb-3 mb-4">
              <h3 className="text-sm font-bold text-neutral-900">
                Provision New Account
              </h3>
              <button
                onClick={() => setShowWalletModal(false)}
                className="w-7 h-7 rounded-full bg-neutral-100 text-neutral-500 hover:text-neutral-800 flex items-center justify-center text-sm"
              >
                ✕
              </button>
            </div>
            <form onSubmit={handleCreateWallet} className="space-y-3.5 text-xs">
              <div>
                <label className="block text-neutral-700 mb-1 font-semibold">Currency</label>
                <select
                  value={newCurrency}
                  onChange={(e) => setNewCurrency(e.target.value as Currency)}
                  className="w-full font-mono border border-neutral-300 px-3 py-2 rounded-xl bg-white text-neutral-900 focus:outline-none focus:border-emerald-600"
                >
                  {CURRENCIES.map((c) => (
                    <option key={c} value={c}>
                      {c}
                    </option>
                  ))}
                </select>
              </div>
              <div>
                <label className="block text-neutral-700 mb-1 font-semibold">
                  Initial Deposit
                </label>
                <input
                  type="number"
                  step="0.01"
                  min="0"
                  value={initialDeposit}
                  onChange={(e) => setInitialDeposit(e.target.value)}
                  className="w-full font-mono tabular-nums border border-neutral-300 px-3 py-2 rounded-xl text-neutral-900 focus:outline-none focus:border-emerald-600"
                />
              </div>
              <div className="pt-2 flex justify-end gap-2">
                <button
                  type="button"
                  onClick={() => setShowWalletModal(false)}
                  className="px-4 py-2 border border-neutral-300 rounded-full text-neutral-700 hover:bg-neutral-50"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  className="px-5 py-2 bg-[#141b16] hover:bg-black text-white rounded-full font-medium"
                >
                  POST /api/v1/accounts
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Modal: Linked Transfer Inspector */}
      {inspectedTransfer && (
        <div className="fixed inset-0 bg-black/40 backdrop-blur-xs flex items-center justify-center p-4 z-50">
          <div className="bg-white border border-neutral-200 rounded-3xl w-full max-w-md p-6 font-mono text-xs shadow-2xl">
            <div className="flex justify-between items-center border-b border-neutral-100 pb-3 mb-4">
              <span className="font-sohne font-bold text-neutral-900 text-sm">
                Transfer Audit Record
              </span>
              <button
                onClick={() => setInspectedTransfer(null)}
                className="w-7 h-7 rounded-full bg-neutral-100 text-neutral-500 hover:text-neutral-800 flex items-center justify-center text-sm"
              >
                ✕
              </button>
            </div>
            <div className="space-y-2.5 text-[11px]">
              <div className="flex justify-between">
                <span className="text-neutral-500">Transfer ID:</span>
                <span className="text-neutral-900 font-bold">{inspectedTransfer.id}</span>
              </div>
              <div className="flex justify-between">
                <span className="text-neutral-500">Idempotency Key:</span>
                <span className="text-neutral-900 font-bold">{inspectedTransfer.idempotencyKey}</span>
              </div>
              <div className="flex justify-between">
                <span className="text-neutral-500">Source Account:</span>
                <span className="text-neutral-900">{inspectedTransfer.sourceAccountId}</span>
              </div>
              <div className="flex justify-between">
                <span className="text-neutral-500">Destination Account:</span>
                <span className="text-neutral-900">{inspectedTransfer.destinationAccountId}</span>
              </div>
              <div className="flex justify-between">
                <span className="text-neutral-500">Amount:</span>
                <span className="text-neutral-900 font-bold text-xs">
                  {formatCurrency(inspectedTransfer.amount, inspectedTransfer.currency)}
                </span>
              </div>
              <div className="flex justify-between">
                <span className="text-neutral-500">Status:</span>
                <span className="text-emerald-700 font-bold">{inspectedTransfer.status}</span>
              </div>
              {inspectedTransfer.failureReason && (
                <div className="flex justify-between text-rose-700">
                  <span>Failure Reason:</span>
                  <span>{inspectedTransfer.failureReason}</span>
                </div>
              )}
              <div className="flex justify-between">
                <span className="text-neutral-500">Created At:</span>
                <span className="text-neutral-900">{inspectedTransfer.createdAt}</span>
              </div>
              {inspectedTransfer.completedAt && (
                <div className="flex justify-between">
                  <span className="text-neutral-500">Completed At:</span>
                  <span className="text-neutral-900">{inspectedTransfer.completedAt}</span>
                </div>
              )}
            </div>
          </div>
        </div>
      )}

      {/* Modal: 6 Logo Concepts Showcase */}
      <LogoConceptsModal
        isOpen={showLogoModal}
        onClose={() => setShowLogoModal(false)}
      />
    </div>
  );
}
