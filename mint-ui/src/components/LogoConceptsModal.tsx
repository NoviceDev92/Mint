import React from 'react';

interface LogoConceptsModalProps {
  isOpen: boolean;
  onClose: () => void;
}

export const LogoConceptsModal: React.FC<LogoConceptsModalProps> = ({
  isOpen,
  onClose,
}) => {
  if (!isOpen) return null;

  const concepts = [
    {
      id: 1,
      title: '1. The Mint Monogram',
      badge: 'Selected (My favourite)',
      isSelected: true,
      description:
        'An abstract M constructed from two interlocking shapes, enclosed in a circular coin-like silhouette.',
      icon: (
        <svg viewBox="0 0 100 100" fill="none" className="w-12 h-12">
          <circle cx="50" cy="50" r="44" stroke="#10b981" strokeWidth="2" strokeDasharray="3 3" opacity="0.6" />
          <path
            d="M26 72 L26 38 C26 28 34 24 42 32 L50 42 L58 32 C66 24 74 28 74 38 L74 52"
            stroke="#10b981"
            strokeWidth="8"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
          <path
            d="M34 56 L42 66 C46 71 54 71 58 66 L74 48 L74 72"
            stroke="#34d399"
            strokeWidth="8"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
          <circle cx="50" cy="42" r="3" fill="#6ee7b7" />
        </svg>
      ),
    },
    {
      id: 2,
      title: '2. The Mint Mark',
      badge: 'Concept 2',
      isSelected: false,
      description:
        'A custom symbol inspired by the stamp used by traditional coin mints. Feels established and trustworthy.',
      icon: (
        <svg viewBox="0 0 100 100" fill="none" className="w-12 h-12">
          <rect x="18" y="18" width="64" height="64" rx="14" stroke="#10b981" strokeWidth="3" fill="#0f1712" />
          <polygon points="50,26 62,38 74,38 74,50 86,62 74,74 74,74 62,74 50,86 38,74 26,74 26,62 14,50 26,38 38,38" fill="none" stroke="#34d399" strokeWidth="2.5" opacity="0.5" />
          <path d="M35 62 L50 35 L65 62 M40 54 L60 54" stroke="#10b981" strokeWidth="6" strokeLinecap="round" />
        </svg>
      ),
    },
    {
      id: 3,
      title: '3. The Coin Sprout',
      badge: 'Concept 3',
      isSelected: false,
      description:
        'A subtle fusion of a coin and a leaf. Communicates mint green without being overly literal.',
      icon: (
        <svg viewBox="0 0 100 100" fill="none" className="w-12 h-12">
          <circle cx="50" cy="50" r="42" stroke="#10b981" strokeWidth="3" />
          <path d="M50 72 C50 72 32 60 32 44 C32 30 50 26 50 26 C50 26 68 30 68 44 C68 60 50 72 50 72 Z" fill="#10b981" fillOpacity="0.25" stroke="#10b981" strokeWidth="5" />
          <path d="M50 34 L50 64 M50 48 C56 42 62 46 62 46" stroke="#34d399" strokeWidth="4" strokeLinecap="round" />
        </svg>
      ),
    },
    {
      id: 4,
      title: '4. The Ledger Loop',
      badge: 'Concept 4',
      isSelected: false,
      description:
        'Interconnected rings representing transactions, accounting entries and financial continuity.',
      icon: (
        <svg viewBox="0 0 100 100" fill="none" className="w-12 h-12">
          <circle cx="38" cy="50" r="24" stroke="#10b981" strokeWidth="6" opacity="0.9" />
          <circle cx="62" cy="50" r="24" stroke="#34d399" strokeWidth="6" opacity="0.9" />
          <path d="M50 32 C54 37 56 43 56 50 C56 57 54 63 50 68 C46 63 44 57 44 50 C44 43 46 37 50 32 Z" fill="#6ee7b7" fillOpacity="0.4" />
        </svg>
      ),
    },
    {
      id: 5,
      title: '5. The Ledger Stack',
      badge: 'Concept 5',
      isSelected: false,
      description:
        'Three carefully aligned layers, representing records, balances and transaction history.',
      icon: (
        <svg viewBox="0 0 100 100" fill="none" className="w-12 h-12">
          <path d="M22 36 L50 22 L78 36 L50 50 Z" stroke="#10b981" strokeWidth="5" fill="#10b981" fillOpacity="0.2" strokeLinejoin="round" />
          <path d="M22 52 L50 66 L78 52" stroke="#34d399" strokeWidth="5" strokeLinecap="round" strokeLinejoin="round" />
          <path d="M22 68 L50 82 L78 68" stroke="#059669" strokeWidth="5" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      ),
    },
    {
      id: 6,
      title: '6. The Coin Press',
      badge: 'Concept 6',
      isSelected: false,
      description:
        'An abstract mechanical press striking a coin. A more distinctive interpretation of the manufacturing meaning of Mint.',
      icon: (
        <svg viewBox="0 0 100 100" fill="none" className="w-12 h-12">
          <rect x="36" y="18" width="28" height="22" rx="4" fill="#0f1712" stroke="#10b981" strokeWidth="3" />
          <path d="M50 40 L50 54" stroke="#34d399" strokeWidth="6" strokeLinecap="round" />
          <ellipse cx="50" cy="70" rx="34" ry="16" fill="#10b981" fillOpacity="0.25" stroke="#10b981" strokeWidth="4" />
          <ellipse cx="50" cy="67" rx="24" ry="10" stroke="#34d399" strokeWidth="2" strokeDasharray="3 3" />
        </svg>
      ),
    },
  ];

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/40 backdrop-blur-xs">
      <div className="relative w-full max-w-2xl bg-white rounded-3xl p-6 sm:p-8 shadow-2xl border border-neutral-100 max-h-[90vh] overflow-y-auto">
        {/* Header */}
        <div className="flex items-start justify-between pb-4 border-b border-neutral-100">
          <div>
            <div className="inline-flex items-center gap-2 px-2.5 py-1 rounded-full bg-emerald-50 text-emerald-800 text-xs font-medium mb-1.5">
              <span>Brand Identity</span>
              <span>•</span>
              <span>Concept 1 Active</span>
            </div>
            <h2 className="text-xl font-bold tracking-tight text-neutral-900">
              6 Logo Concepts for Mint
            </h2>
            <p className="text-xs sm:text-sm text-neutral-500 mt-1">
              Selected <strong>Concept 1: The Mint Monogram</strong> — modern, trustworthy, and coin-inspired.
            </p>
          </div>
          <button
            onClick={onClose}
            className="w-8 h-8 rounded-full bg-neutral-100 hover:bg-neutral-200 text-neutral-600 flex items-center justify-center text-sm transition-colors"
          >
            ✕
          </button>
        </div>

        {/* Grid of Concepts */}
        <div className="grid grid-cols-1 sm:grid-cols-2 gap-4 mt-6">
          {concepts.map((concept) => (
            <div
              key={concept.id}
              className={`relative rounded-2xl p-4.5 border transition-all ${
                concept.isSelected
                  ? 'bg-emerald-50/40 border-emerald-500 ring-2 ring-emerald-500/20'
                  : 'bg-neutral-50/70 border-neutral-200/80 hover:border-neutral-300'
              }`}
            >
              <div className="flex items-start gap-3.5">
                <div className="w-14 h-14 rounded-xl bg-[#0f1712] flex items-center justify-center shrink-0 shadow-xs">
                  {concept.icon}
                </div>
                <div className="flex-1 min-w-0">
                  <div className="flex items-center gap-2 flex-wrap mb-1">
                    <span className="font-semibold text-sm text-neutral-900">
                      {concept.title}
                    </span>
                    {concept.isSelected ? (
                      <span className="text-[10px] font-bold uppercase tracking-wider px-2 py-0.5 rounded-full bg-emerald-600 text-white shadow-xs">
                        {concept.badge}
                      </span>
                    ) : (
                      <span className="text-[10px] font-medium text-neutral-500 px-1.5 py-0.5 rounded-md bg-neutral-200/60">
                        {concept.badge}
                      </span>
                    )}
                  </div>
                  <p className="text-xs text-neutral-600 leading-relaxed">
                    {concept.description}
                  </p>
                </div>
              </div>
            </div>
          ))}
        </div>

        {/* Footer Note */}
        <div className="mt-6 pt-4 border-t border-neutral-100 flex flex-col sm:flex-row items-center justify-between gap-3 text-xs text-neutral-500">
          <span>Active in App: <strong>Concept 1 (The Mint Monogram)</strong></span>
          <button
            onClick={onClose}
            className="w-full sm:w-auto px-5 py-2.5 bg-neutral-900 hover:bg-black text-white rounded-full font-medium transition-colors"
          >
            Done Viewing
          </button>
        </div>
      </div>
    </div>
  );
};
