const path = require('node:path')
const sync = require('./site.cjs')

let site
let previous
hexo.extend.filter.register('after_init', async function () {
  if (!['generate', 'g', 'deploy', 'd', 'server', 's'].includes(this.env.cmd)) return
  site = sync.settings(this.base_dir, 'Hexo', this.config.url, {
    postsPath: path.relative(this.base_dir, path.join(this.source_dir, '_posts')).split(path.sep).join('/'),
    ...this.config.mobwriter
  })
  previous = await sync.liveCatalog(site)
  await sync.pull(site, previous)
})

hexo.extend.filter.register('after_post_render', data => {
  if (site && data.layout === 'post') data.content = '<div data-mobwriter-body>' + data.content + '</div>'
  return data
}, 100)

hexo.extend.generator.register('mobwriter', async function (locals) {
  if (!site) return []
  const posts = []
  for (const post of locals.posts.toArray()) {
    const relative = path.relative(this.base_dir, post.full_source).split(path.sep).join('/')
    if (relative.startsWith(site.postsPath + '/') && relative.endsWith('.md')) {
      posts.push(await sync.makePost(site, previous, relative, post.permalink, post.path.endsWith('/') ? post.path + 'index.html' : post.path))
    }
  }
  const routes = [{ path: sync.catalog, data: sync.manifest(site, posts) }]
  for await (const [path, bytes] of sync.resources(site, previous, posts)) routes.push({ path, data: bytes })
  return routes
})
