// 单文件离线交付。所有资源在构建时合并，打开时无需前端服务或后端。
import { build } from 'vite';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const { output } = await build({
  root, configFile: false, publicDir: false,
  build: {
    write: false, cssCodeSplit: false,
    rollupOptions: {
      input: root + 'src/pilot/main.jsx',
      output: { format: 'iife', inlineDynamicImports: true },
    },
  },
});
const script = output.find(o => o.type === 'chunk').code;
const styles = output.filter(o => o.fileName.endsWith('.css')).map(o => o.source).join('\n');
if (!styles || !script) throw new Error('离线资源不完整');
const page = (await readFile(root + 'pilot.html', 'utf8'))
  .replace('</head>', () => '<style>' + styles + '</style></head>')
  .replace(/<script[^>]*><\/script>/, () => '<script>' + script.replaceAll('</script', '<\\/script') + '</script>');
await mkdir(root + 'dist', { recursive: true });
await writeFile(root + 'dist/pilot-offline.html', page);
console.log('离线文件 dist/pilot-offline.html');
