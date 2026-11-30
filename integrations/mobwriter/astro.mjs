import fs from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { load } from 'cheerio'
import sync from './site.cjs'

async function* markdownFiles(dir) {
  for (const entry of await fs.readdir(dir, { withFileTypes: true })) {
    const file = path.join(dir, entry.name)
    if (entry.isDirectory()) yield* markdownFiles(file)
    else if (entry.isFile() && entry.name.endsWith('.md')) yield file
  }
}

export default function mobwriter(options = {}) {
  let site, previous
  return {
    name: 'mobwriter',
    hooks: {
      'astro:config:setup': async ({ command, config }) => {
        if (command !== 'build') return
        if (!config.site) throw Error('Set site in the Astro config for MobWriter')
        const url = new URL(config.base, config.site)
        site = sync.settings(fileURLToPath(config.root), 'Astro', url, options)
        previous = await sync.liveCatalog(site)
        await sync.pull(site, previous)
      },
      'astro:build:done': async ({ dir }) => {
        if (!site) return
        const output = fileURLToPath(dir)
        const directory = await sync.localFile(site.root, site.postsPath)
        const posts = []
        for await (const source of markdownFiles(directory)) {
          const relative = path.relative(site.root, source).split(path.sep).join('/')
          const meta = sync.frontMatter(await fs.readFile(source))
          if (meta.draft || meta.private || meta.password || meta.published === false) continue
          const slug = relative.slice(site.postsPath.length + 1, -3)
          const route = options.route ? options.route(slug, meta) : 'blog/' + (meta.slug ?? slug) + '/'
          const post = await sync.makePost(site, previous, relative, route)
          const pathname = decodeURIComponent(new URL(post.url).pathname.slice(site.base.pathname.length))
          const candidates = pathname.endsWith('/') ? [pathname + 'index.html'] : [pathname, pathname + '.html', pathname + '/index.html']
          let marked = false
          for (const candidate of candidates) {
            const file = await sync.localFile(output, candidate)
            const stat = await fs.stat(file).catch(e => { if (e.code !== 'ENOENT') throw e })
            if (!stat?.isFile()) continue
            const $ = load(await fs.readFile(file, 'utf8'))
            sync.articleBody($, options.bodySelector).attr('data-mobwriter-body', '')
            await sync.atomicWrite(file, $.html())
            post.file = candidate
            marked = true
            break
          }
          if (!marked) throw Error('MobWriter article route does not match the generated page. Set route(slug, meta).')
          posts.push(post)
        }
        for await (const [name, bytes] of sync.resources(site, previous, posts)) {
          await sync.atomicWrite(await sync.localFile(output, name), bytes)
        }
        await sync.atomicWrite(path.join(output, sync.catalog), sync.manifest(site, posts))
      }
    }
  }
}
