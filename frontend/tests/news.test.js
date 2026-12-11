import test from 'node:test'
import assert from 'node:assert/strict'
import { safeHttpUrl, safeCoverUrl, articleTime, buildEventQuery, eventLanguage, readCurrentUser } from '../src/utils/news.js'

test('only direct HTTP(S) URLs without embedded credentials can be shown as links', () => {
  assert.equal(safeHttpUrl('https://example.com/article?a=1'), 'https://example.com/article?a=1')
  for (const url of ['javascript:alert(1)', 'data:image/svg+xml,test', 'file:///test', '//example.com/a', 'https://user:pass@example.com/a', '', null]) {
    assert.equal(safeHttpUrl(url), '')
  }
})

test('unknown publication times are distinct from collection times', () => {
  assert.equal(articleTime({}), '发布时间未知')
  assert.match(articleTime({ publishedAt: 'invalid', collectedAt: '2026-11-25T00:30:00Z' }), /^采集于 .*08:30（发布时间未知）$/)
  assert.match(articleTime({ publishedAt: '2026-11-25T00:30:00Z' }), /^发布于 .*08:30$/)
})

test('custom range sends inclusive dates instead of stale preset or display time buckets', () => {
  assert.equal(buildEventQuery(), '')
  assert.equal(buildEventQuery({ date: 'week' }), 'date=week')
  const query = new URLSearchParams(buildEventQuery({ category: 'paper', source: 'arXiv', search: '  多模态  ', date: 'custom', dateFrom: '2026-11-01', dateTo: '2026-11-25' }))
  assert.equal(query.get('category'), 'paper')
  assert.equal(query.get('source'), 'arXiv')
  assert.equal(query.get('search'), '多模态')
  assert.equal(query.get('dateFrom'), '2026-11-01')
  assert.equal(query.get('dateTo'), '2026-11-25')
  assert.equal(query.has('date'), false)
})

test('malformed saved session cannot crash public homepage', () => {
  assert.equal(readCurrentUser({ getItem: () => '{malformed' }), null)
  assert.equal(readCurrentUser({ getItem: () => '{"email":5}' }), null)
  assert.deepEqual(readCurrentUser({ getItem: () => '{"email":"user@example.com","role":"USER"}' }), { email: 'user@example.com', role: 'USER' })
})



test('cover images allow only the exact database-backed same-origin routes or safe HTTP(S)', () => {
  assert.equal(safeCoverUrl('/api/events/1/cover'), '/api/events/1/cover')
  assert.equal(safeCoverUrl('/api/articles/42/cover'), '/api/articles/42/cover')
  assert.equal(safeCoverUrl('https://example.com/image.jpg'), 'https://example.com/image.jpg')
  for (const url of [
    '//evil.example/image.jpg', '/api/events/0/cover', '/api/articles/01/cover',
    '/api/events/-1/cover', '/api/sources/1/cover', '/api/events/1/cover?url=https://evil.example',
    '/api/events/1/cover#fragment', '/api/events/1/cover/', '/api/events/1/cover\n',
    '/api/articles/1/../2/cover', '/some/image.jpg', 'javascript:alert(1)', 'data:image/png,test',
  ]) assert.equal(safeCoverUrl(url), '')
  // Expanding the image routes must not expand links that open original articles.
  assert.equal(safeHttpUrl('/api/events/1/cover'), '')
})



test('feed language separates Chinese headlines and English papers without looking at the source name', () => {
  assert.equal(eventLanguage({ title: 'DeepSeek 发布新模型', summary: 'An English summary.' }), 'zh')
  assert.equal(eventLanguage({ title: 'Training-Free Road Detection on Public Datasets', summary: '中文摘要' }), 'en')
  assert.equal(eventLanguage({ title: 'GPT-4o', summary: '发布了新的语音功能。' }), 'zh')
  assert.equal(eventLanguage({ title: '2026', summary: 'A release of a new model.' }), 'en')
  assert.equal(eventLanguage({ title: '新しい生成モデルを公開' }), 'und')
  assert.equal(eventLanguage({ title: '2026' }), 'und')
})
