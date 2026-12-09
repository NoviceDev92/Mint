import React from 'react';

interface MintMonogramLogoProps {
  size?: number;
  className?: string;
  showText?: boolean;
}

/**
 * Concept 1: The Mint Monogram (Selected)
 * An abstract M constructed from two interlocking shapes, enclosed in a circular coin-like silhouette.
 */
export const MintMonogramLogo: React.FC<MintMonogramLogoProps> = ({
  size = 40,
  className = '',
  showText = false,
}) => {
  return (
    <div className={`inline-flex items-center gap-2.5 ${className}`}>
      <div
        className="relative flex items-center justify-center rounded-2xl bg-[#0f1712] shadow-sm ring-1 ring-black/5"
        style={{ width: size, height: size }}
        title="The Mint Monogram: Two interlocking shapes forming an abstract M within a coin silhouette"
      >
        <svg
          viewBox="0 0 100 100"
          fill="none"
          xmlns="http://www.w3.org/2000/svg"
          className="w-[72%] h-[72%]"
        >
          {/* Circular coin rim subtle groove */}
          <circle
            cx="50"
            cy="50"
            r="46"
            stroke="#10b981"
            strokeWidth="1.5"
            strokeDasharray="2 4"
            className="opacity-40"
          />

          {/* Interlocking Shape 1: Left loop and center downward swoosh */}
          <path
            d="M24 74 L24 38 C24 28 32 24 40 32 L50 44 L60 32 C68 24 76 28 76 38 L76 50"
            stroke="#10b981"
            strokeWidth="9"
            strokeLinecap="round"
            strokeLinejoin="round"
          />

          {/* Interlocking Shape 2: Right loop and interlocking under-wrap */}
          <path
            d="M32 58 L42 70 C46 75 54 75 58 70 L76 48 L76 74"
            stroke="#34d399"
            strokeWidth="9"
            strokeLinecap="round"
            strokeLinejoin="round"
          />

          {/* Mint luminous node at intersection point */}
          <circle cx="50" cy="44" r="3.5" fill="#a7f3d0" />
        </svg>
      </div>

      {showText && (
        <span className="text-xl font-bold tracking-tight text-[#0f172a]">
          Mint
        </span>
      )}
    </div>
  );
};
