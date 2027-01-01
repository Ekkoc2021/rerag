import { readFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { preview } from 'vite'

const tools = new Map([
  ['/mark.svg', 'image/svg+xml'],
  ['/lab.html', 'text/html'],
  ['/console.html', 'text/html'],
  ['/iam.html', 'text/html'],
  ['/iam.css', 'text/css'],
  ['/iam.js', 'text/javascript'],
  ['/account.html', 'text/html'],
  ['/account.js', 'text/javascript'],
  ['/account.css', 'text/css'],
])

// This origin serves the built admin UI. It never gets the workspace's learner identity.
export function previewAdmin({ assets, workspace, upstream }) {
  const host = '127.0.0.1'
  const port = 18181
  const authority = host + ':' + port
  return preview({
    root: fileURLToPath(new URL('.', import.meta.url)),
    configFile: false,
    base: '/admin/',
    logLevel: 'error',
    preview: {
      host,
      port,
      strictPort: true,
      open: false,
      cors: false,
      proxy: { '^/api/v1/': { target: upstream, changeOrigin: false } },
    },
    plugins: [
      {
        name: 'rerag-desktop',
        configurePreviewServer(server) {
          server.middlewares.use((req, res, next) => {
            const path = req.url.split('?')[0]
            const { origin, 'sec-fetch-site': site } = req.headers
            if (
              req.headers.host !== authority ||
              (origin && origin !== 'http://' + authority) ||
              (path.startsWith('/api/') && site && site !== 'same-origin')
            ) {
              res.writeHead(403).end()
              return
            }
            res.setHeader('X-Frame-Options', 'DENY')
            res.setHeader('Referrer-Policy', 'no-referrer')
            if (path === '/') {
              res.writeHead(302, { Location: workspace + '/' }).end()
            } else if (req.method === 'GET' && tools.has(path)) {
              readFile(new URL(path.slice(1), assets)).then((data) => {
                res
                  .writeHead(200, {
                    'Content-Type': tools.get(path) + '; charset=utf-8',
                    'Cache-Control': 'no-store',
                  })
                  .end(data)
              }, next)
            } else {
              next()
            }
          })
        },
      },
    ],
  })
}
