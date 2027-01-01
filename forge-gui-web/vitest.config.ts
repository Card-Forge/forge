import { defineConfig } from 'vitest/config';

// The browser client's own tests. They run on Node, and one that draws the page asks for happy-dom in its first line
export default defineConfig({
  // The language file is outside this module, and a test that uses happy-dom may only load files from the folders listed here
  server: { fs: { allow: ['..'] } },
  test: {
    include: ['src/test/ts/**/*.test.ts'],
    setupFiles: ['src/test/ts/text-setup.ts'],
  },
});
