import { test } from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import sync from '../site.cjs'

test('building an unrelated article keeps the published edit, independent of file dates', async t => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), 'mobwriter-sync-'))
  t.after(() => fs.rm(dir, { recursive: true, force: true }))
  const site = sync.settings(dir, 'Hexo', 'https://example.org/blog/', {
    postsPath: 'posts', repository: 'example/blog', branch: 'pages', outputDirectory: ''
  })
  await fs.mkdir(path.join(dir, 'posts'))
  const a = path.join(dir, 'posts/travel.md')
  const b = path.join(dir, 'posts/books.md')
  const original = Buffer.from('---\ntitle: Travel\n---\nOriginal')
  await fs.writeFile(a, original)
  await fs.utimes(a, new Date(0), new Date('2040-01-01'))
  await fs.writeFile(b, 'New book review')
  const remote = { path: 'posts/travel.md', sha: 'a'.repeat(40), previous: [sync.digest(original)],
    url: 'travel/', title: 'Travel', date: '2026-01-01' }
  const fetchPage = async () => new Response('<article data-mobwriter-body><p>Published on phone</p><pre class="mermaid">flowchart LR\nA--&gt;B</pre></article>')
  await sync.pull(site, { posts: [remote] }, fetchPage)
  const text = await fs.readFile(a, 'utf8')
  assert.match(text, /Published on phone/)
  assert.match(text, /```mermaid\nflowchart LR\nA-->B\n```/)
  assert.equal(await fs.readFile(b, 'utf8'), 'New book review')
  await fs.writeFile(a, 'Next desktop publication')
  await sync.pull(site, { posts: [remote] }, fetchPage)
  assert.equal(await fs.readFile(a, 'utf8'), 'Next desktop publication')
})

test('rejects traversal and symlinks before writing a published post', async t => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), 'mobwriter-path-'))
  t.after(() => fs.rm(dir, { recursive: true, force: true }))
  await fs.symlink(os.tmpdir(), path.join(dir, 'link'))
  await assert.rejects(sync.localFile(dir, '../escape.md'))
  await assert.rejects(sync.localFile(dir, 'link/escape.md'))
})
