/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{js,ts,jsx,tsx}'],
  theme: {
    extend: {
      fontFamily: {
        sans: ['"IBM Plex Sans Arabic"', 'system-ui', 'sans-serif'],
      },
      colors: {
        canvas: 'var(--bg-canvas)',
        surface: 'var(--bg-surface)',
        'surface-dark': 'var(--bg-surface-dark)',
        ink: 'var(--text-primary)',
        'ink-muted': 'var(--text-muted)',
        brand: {
          amber: 'var(--brand-amber)',
          cyan: 'var(--brand-cyan)',
          emerald: 'var(--brand-emerald)',
        },
      },
      borderRadius: {
        card: 'var(--radius-card)',
        pill: 'var(--radius-pill)',
      },
      boxShadow: {
        soft: 'var(--shadow-soft)',
        elevated: 'var(--shadow-elevated)',
        glow: 'var(--shadow-glow)',
      },
    },
  },
  plugins: [],
};
