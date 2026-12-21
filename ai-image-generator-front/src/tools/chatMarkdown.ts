import MarkdownIt from 'markdown-it'
import hljs from 'highlight.js/lib/common'
import katex from 'katex'

import type { Source } from './chatReply'

const markdown = new MarkdownIt({ html: false, breaks: true, linkify: true })
const escape = markdown.utils.escapeHtml

function formula(source: string, displayMode: boolean) {
  return katex.renderToString(source, { displayMode, throwOnError: false, trust: false })
}

markdown.inline.ruler.after('escape', 'chat_inline_math', (state, silent) => {
  const start = state.pos
  if (state.src[start] !== '$') return false
  const expression = state.src[start + 1] === '$' ? /^\$\$((?:\\.|[^$\n])+)\$\$/ : /^\$((?:\\.|[^$\n])+)\$/
  const match = expression.exec(state.src.slice(start))
  if (!match?.[1] || /^\s|\s$/.test(match[1])) return false
  if (!silent) state.push('chat_inline_math', 'math', 0).content = match[1]
  state.pos += match[0].length
  return true
})
markdown.renderer.rules.chat_inline_math = (tokens, index) => formula(tokens[index]!.content, false)

markdown.block.ruler.before('fence', 'chat_block_math', (state, start, end, silent) => {
  const first = state.getLines(start, start + 1, 0, false).trim()
  if (!first.startsWith('$$')) return false
  let next = start + 1
  let content = first.slice(2)
  if (content.endsWith('$$')) content = content.slice(0, -2)
  else {
    while (next < end && !state.getLines(next, next + 1, 0, false).trim().endsWith('$$')) next++
    if (next >= end) return false
    content += '\n' + state.getLines(start + 1, next + 1, 0, false).trimEnd().slice(0, -2)
    next++
  }
  if (!silent) {
    const token = state.push('chat_block_math', 'math', 0)
    token.content = content
    token.map = [start, next]
    state.line = next
  }
  return true
})
markdown.renderer.rules.chat_block_math = (tokens, index) => formula(tokens[index]!.content, true)

markdown.core.ruler.after('inline', 'chat_tasks', state => {
  for (const token of state.tokens) {
    const children = token.children
    const first = children?.[0]
    if (token.type !== 'inline' || !children || first?.type !== 'text') continue
    const task = /^\[([xX ])\] /.exec(first.content)
    if (!task) continue
    first.content = first.content.slice(task[0].length)
    const checkbox = new state.Token('chat_task', 'input', 0)
    checkbox.meta = { checked: task[1]?.toLowerCase() === 'x' }
    children.unshift(checkbox)
  }
})
markdown.renderer.rules.chat_task = (tokens, index) =>
  '<input type="checkbox" disabled' + (tokens[index]!.meta?.checked ? ' checked' : '') + '> '

const linkEnd = markdown.renderer.rules.link_close
markdown.renderer.rules.link_open = (tokens, index, options, env) => {
  if (env?.disableLinks) return ''
  const token = tokens[index]!
  const citation = /^聊天引用-(\d+)$/.exec(String(token.attrGet('title') ?? ''))
  const source = citation && (env?.citations as Source[] | undefined)?.[Number(citation[1])]
  if (citation && source) {
    token.attrSet('class', 'chat-citation')
    token.attrSet('data-citation', citation[1]!)
    token.attrSet('title', source.title || source.siteName || source.url)
  }
  token.attrSet('target', '_blank')
  token.attrSet('rel', 'noopener noreferrer')
  return markdown.renderer.renderToken(tokens, index, options)
}
markdown.renderer.rules.link_close = (tokens, index, options, env, renderer) =>
  env?.disableLinks ? '' : linkEnd?.(tokens, index, options, env, renderer) ?? renderer.renderToken(tokens, index, options)

export function renderChatMarkdown(source: string, citations: Source[] = [], disableLinks = false) {
  const diagrams: string[] = []
  const points = Array.from(source)
  const length = points.length
  const numbers = new Map<string, number>()
  for (const citation of citations) {
    if (citation.endIndex > 0 && !numbers.has(citation.url)) numbers.set(citation.url, numbers.size + 1)
  }
  for (const [index, citation] of citations.map((entry, index) => [index, entry] as const)
    .sort((left, right) => right[1].endIndex - left[1].endIndex || right[0] - left[0])) {
    if (!/^https?:\/\//i.test(citation.url) || citation.endIndex < 1 || citation.endIndex > length) continue
    points.splice(citation.endIndex, 0, '[' + numbers.get(citation.url) + '](<' + citation.url.replaceAll('>', '%3E').replaceAll('<', '%3C')
      + '> "聊天引用-' + index + '")')
  }
  source = points.join('')
  const tokens = markdown.parse(source, {})
  const fences = tokens.filter(token => token.type === 'fence')
  const index = new Map(fences.map((token, position) => [token, position]))
  const renderer = markdown.renderer
  renderer.rules.fence = (items, position) => {
    const token = items[position]!
    const language = token.info.trim().split(/\s+/)[0] || ''
    const code = language && hljs.getLanguage(language)
      ? hljs.highlight(token.content, { language, ignoreIllegals: true }).value : escape(token.content)
    const diagram = language === 'mermaid'
    if (diagram) diagrams.push(token.content)
    return '<section class="chat-code"><header><span>' + escape(language || '代码') + '</span>'
      + (diagram ? '<button type="button" data-diagram="' + (diagrams.length - 1) + '">图表／源码</button>' : '')
      + '<button type="button" data-copy-code="' + index.get(token) + '">复制</button></header>'
      + '<pre><code>' + code + '</code></pre>' + (diagram ? '<div class="chat-diagram" hidden></div>' : '') + '</section>'
  }
  return { html: renderer.render(tokens, markdown.options, { citations, disableLinks }), diagrams, code: fences.map(token => token.content) }
}
