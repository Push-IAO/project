/** @type {import('tailwindcss').Config} */
module.exports = {
  content: ['./App.{js,jsx,ts,tsx}', './src/**/*.{js,jsx,ts,tsx}'],
  presets: [require('nativewind/preset')],
  theme: {
    extend: {
      colors: {
        basalt: '#14110f',
        'basalt-soft': '#1e1a17',
        obsidian: '#121719',
        forest: '#132922',
        'forest-soft': '#1c3a30',
        ivory: '#faf6ef',
        parchment: '#f4efe6',
        linen: '#fffdf9',
        sand: '#eae2d4',
        'sand-strong': '#ddd2bf',
        espresso: '#171412',
        mineral: '#524b45',
        'mineral-soft': '#706860',
        tomato: '#c93824',
        vermilion: '#e04a32',
        sage: '#24614b',
        mint: '#46b58b',
        saffron: '#b86d0a',
        gold: '#e6a234',
      },
    },
  },
  plugins: [],
}
