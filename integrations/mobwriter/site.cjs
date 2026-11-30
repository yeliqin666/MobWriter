const fs = require('node:fs/promises')
const path = require('node:path')
const { createHash, randomUUID } = require('node:crypto')
const { execFileSync } = require('node:child_process')
const { load } = require('cheerio')
const yaml = require('yaml')
const Turndown = require('turndown')
const { gfm } = require('turndown-plugin-gfm')

const catalog = 'mobwriter/site.json'
const digest = bytes => createHash('sha1').update('blob ' + bytes.length + '\0').update(bytes).digest('hex')
const git = (cwd, args) => execFileSync('git', args, { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim()
const list = value => (Array.isArray(value) ? value.flat(Infinity) : value ? [value] : []).map(String)

function safePath(value) {
  if (typeof value !== 'string' || value.split('/').some(p => !p || p === '.' || p === '..' || /[\\\x00-\x1f]/.test(p))) {
    throw Error('Invalid MobWriter content path')
  }
  return value
}

async function localFile(root, relative) {
  let current = root
  for (const segment of safePath(relative).split('/')) {
    current = path.join(current, segment)
    const stat = await fs.lstat(current).catch(e => { if (e.code !== 'ENOENT') throw e })
    if (stat?.isSymbolicLink()) throw Error('MobWriter content path crosses a symbolic link')
  }
  return current
}

async function atomicWrite(file, bytes) {
  await fs.mkdir(path.dirname(file), { recursive: true })
  const temporary = file + '.' + randomUUID() + '.tmp'
  try {
    await fs.writeFile(temporary, bytes, { flag: 'wx' })
    await fs.rename(temporary, file)
  } finally { await fs.rm(temporary, { force: true }) }
}

function settings(root, engine, url, options = {}) {
  const base = new URL(url)
  if (base.protocol !== 'https:' || base.username || base.password || base.search || base.hash) throw Error('Set the public HTTPS site URL')
  if (!base.pathname.endsWith('/')) base.pathname += '/'
  const repo = options.repository ?? process.env.GITHUB_REPOSITORY ??
    git(root, ['remote', 'get-url', 'origin']).match(/github\.com[:/]([^/]+\/[^/]+?)(?:\.git)?$/i)?.[1]
  const branch = options.branch ?? process.env.VERCEL_GIT_COMMIT_REF ?? process.env.CF_PAGES_BRANCH ??
    process.env.GITHUB_REF_NAME ?? git(root, ['branch', '--show-current'])
  if (!/^[\w.-]+\/[\w.-]+$/.test(repo) || !branch) throw Error('Set the publishing repository and branch in MobWriter plugin options')
  if (options.outputDirectory) safePath(options.outputDirectory)
  return { root, base, engine, repository: repo, branch, postsPath: safePath(options.postsPath ??
    (engine === 'Hexo' ? 'source/_posts' : 'src/content/blog')), options }
}

function frontMatter(bytes) {
  const match = bytes.toString().match(/^\uFEFF?---\r?\n([\s\S]*?)\r?\n---(?:\r?\n|$)/)
  return match ? yaml.parse(match[1]) || {} : {}
}

function publicUrl(site, route) {
  const url = new URL(route, site.base)
  if (url.origin !== site.base.origin || !url.pathname.startsWith(site.base.pathname)) throw Error('Article URL is outside the blog')
  return url
}

async function liveCatalog(site, fetcher = fetch) {
  const response = await fetcher(new URL(catalog, site.base), { cache: 'no-store', signal: AbortSignal.timeout(20000) })
  if (response.status === 404) return null
  if (!response.ok) throw Error('Could not read the deployed MobWriter catalog: ' + response.status)
  const live = await response.json()
  if (live.version !== 1 || live.repository !== site.repository || live.postsPath !== site.postsPath ||
      live.engine !== site.engine || live.branch !== site.branch || !Array.isArray(live.posts)) throw Error('Published site binding differs from this build')
  return live
}

function articleBody($, selector) {
  for (const rule of [selector, '[data-mobwriter-body]', '[itemprop="articleBody"]', '.post-content', '.article-entry', '.markdown-body', '.entry-content', 'article'].filter(Boolean)) {
    const body = $(rule)
    if (body.length === 1) return body
  }
  throw Error('Mark the article body with data-mobwriter-body')
}

function asMarkdown(html, url, metadata, selector) {
  const $ = load(html)
  const body = articleBody($, selector)
  body.find('script,style,header,nav,footer,button,.headerlink').remove()
  body.find('img[src],a[href]').each((_, element) => {
    const attr = element.name === 'img' ? 'src' : 'href'
    const target = new URL($(element).attr(attr), url)
    if (['http:', 'https:'].includes(target.protocol)) $(element).attr(attr, target.href)
    else $(element).removeAttr(attr)
  })
  const td = new Turndown({ headingStyle: 'atx', codeBlockStyle: 'fenced' })
  td.use(gfm)
  td.keep(['u', 'sub', 'sup', 'mark'])
  td.addRule('mermaid', {
    filter: node => /(?:^|\s)mermaid(?:\s|$)/.test(node.className || '') ||
      (node.nodeName === 'PRE' && node.querySelector('code.language-mermaid')),
    replacement: (_, node) => '\n\n```mermaid\n' + node.textContent.trimEnd() + '\n```\n\n'
  })
  return Buffer.from('---\n' + yaml.stringify(metadata) + '---\n' + td.turndown(body.html()) + '\n')
}

async function pull(site, live, fetcher = fetch) {
  for (const post of live?.posts ?? []) {
    if (!safePath(post.path).startsWith(site.postsPath + '/') || !post.path.endsWith('.md') ||
        !/^[0-9a-f]{40}$/.test(post.sha)) throw Error('Invalid published post')
    const file = await localFile(site.root, post.path)
    const bytes = await fs.readFile(file).catch(e => { if (e.code !== 'ENOENT') throw e })
    const local = bytes && digest(bytes)
    if (local === post.sha || (local && !post.previous?.includes(local))) continue
    if (!bytes) {
      // A tracked deletion is an intentional local change.
      try { git(site.root, ['cat-file', '-e', 'HEAD:' + post.path]); continue } catch {}
    }
    let latest
    if (post.markdown) {
      const response = await fetcher(publicUrl(site, 'mobwriter/markdown/' + post.sha + '.md'), { cache: 'no-store', signal: AbortSignal.timeout(20000) })
      if (!response.ok) throw Error('Could not download published Markdown')
      latest = Buffer.from(await response.arrayBuffer())
      if (digest(latest) !== post.sha) throw Error('Published Markdown changed during download')
    } else try {
      latest = execFileSync('git', ['cat-file', 'blob', post.sha], { cwd: site.root, stdio: ['ignore','pipe','ignore'] })
    } catch {
      // The deployment can come from another checkout. Try the exact published blob
      // before falling back to the article that is actually visible on the site.
      const url = publicUrl(site, post.url)
      const response = await fetcher(url, { cache: 'no-store', signal: AbortSignal.timeout(20000) })
      if (!response.ok) throw Error('Could not download the published article')
      const meta = { ...(bytes ? frontMatter(bytes) : {}), title: post.title, date: post.date,
        tags: post.tags ?? [], categories: post.categories ?? [] }
      if (post.series) meta.series = post.series
      if (post.seriesIndex != null) meta.series_index = post.seriesIndex
      if (site.engine === 'Hexo' && site.options.outputDirectory != null) meta.permalink = url.pathname.slice(site.base.pathname.length)
      latest = asMarkdown(await response.text(), url, meta, site.options.bodySelector)
    }
    if (!latest?.length) throw Error('Empty published article')
    await atomicWrite(file, latest)
  }
}

async function makePost(site, previous, relative, route, file) {
  const bytes = await fs.readFile(await localFile(site.root, relative))
  const meta = frontMatter(bytes)
  if (meta.draft || meta.private || meta.password || meta.published === false) return null
  const sha = digest(bytes)
  const old = previous?.posts.find(p => p.path === relative)
  return {
    ...(file ? { file: safePath(file) } : {}), assets: old?.assets ?? [],
    path: relative, url: publicUrl(site, route).href, sha, title: String(meta.title ?? path.basename(relative, '.md')),
    date: String(meta.date ?? meta.pubDate ?? ''), tags: list(meta.tags), categories: list(meta.categories),
    series: typeof meta.series === 'string' ? meta.series : null, seriesIndex: Number.isInteger(meta.series_index) ? meta.series_index : null,
    revision: old?.sha === sha ? old.revision ?? 1 : (old?.revision ?? 0) + 1,
    markdown: site.options.publishMarkdown === true && meta.mobwriterSource !== false,
    previous: [...new Set([...(old?.previous ?? []), ...(old ? [old.sha] : [])])].filter(s => s !== sha)
  }
}

function manifest(site, posts) {
  const { engine, repository, branch, postsPath } = site
  return JSON.stringify({ version: 1, engine, repository, branch, postsPath, outputDirectory: site.options.outputDirectory, publishMarkdown: site.options.publishMarkdown === true, posts: posts.filter(Boolean) })
}

// Rebuilding the site must also carry forward images uploaded from the phone.
async function* resources(site, previous, posts, fetcher = fetch) {
  for (const post of posts.filter(Boolean)) {
    if (!post.markdown) continue
    const bytes = await fs.readFile(await localFile(site.root, post.path))
    if (digest(bytes) !== post.sha) throw Error('Source changed during build')
    yield ['mobwriter/markdown/' + post.sha + '.md', bytes]
  }
  if (site.options.outputDirectory == null) return
  const packageDir = path.dirname(require.resolve('mermaid/package.json'))
  yield ['mobwriter/mermaid.min.js', await fs.readFile(path.join(packageDir, 'dist/mermaid.min.js'))]
  const media = new Set((previous?.posts ?? []).flatMap(p => p.assets ?? []))
  for (const name of media) {
    const match = /^mobwriter\/media\/([a-f0-9]{64})\.webp$/.exec(name)
    if (!match) throw Error('Invalid MobWriter media path')
    const response = await fetcher(publicUrl(site, name), { signal: AbortSignal.timeout(30000) })
    if (!response.ok) throw Error('Could not restore a published image')
    const bytes = Buffer.from(await response.arrayBuffer())
    if (createHash('sha256').update(bytes).digest('hex') !== match[1]) throw Error('Published image changed')
    yield [name, bytes]
  }
}

module.exports = { resources, catalog, settings, safePath, localFile, atomicWrite, liveCatalog, pull, makePost, manifest, frontMatter, articleBody, asMarkdown, digest }
