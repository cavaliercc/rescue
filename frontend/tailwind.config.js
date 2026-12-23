/** @type {import('tailwindcss').Config} */
export default {
  darkMode: 'class',
  content: ['./index.html', './src/**/*.{vue,js,ts,jsx,tsx}'],
  theme: {
    extend: {
      // 跟着深 / 浅色主题变的文字色（值在 assets/console.css，对比度都够 4.5:1）：灰字用 text-rc-3，别再写 text-gray-*
      textColor: {
        'rc-1': 'var(--rc-text)',
        'rc-2': 'var(--rc-text-2)',
        'rc-3': 'var(--rc-text-3)',
        'rc-success': 'var(--rc-success)',
        'rc-warning': 'var(--rc-warning)',
        'rc-danger': 'var(--rc-danger)',
      },
    },
  },
  plugins: [],
}
