import test from 'node:test'
import assert from 'node:assert/strict'
import { eventCoverage, mergeGroups, canApplyPreview, clusteringErrorMessage } from '../src/utils/clustering.js'

const preview = {
  id: 7, dryRun: true, status: 'SUCCESS', snapshotHash: 'snapshot-of-current-news',
  groups: [
    { articles: [{ id: 1, currentEventId: 10, sourceName: 'A' }, { id: 2, currentEventId: 11, sourceName: 'B' }] },
    { articles: [{ id: 3, currentEventId: 12 }, { id: 4, currentEventId: 12 }] },
  ],
}

test('reports and distinct sources remain different counts', () => {
  assert.equal(eventCoverage({ articleCount: 3, sources: 2 }), '3篇报道 · 2个来源')
  assert.equal(eventCoverage({ articles: [{}, {}], sources: 1 }), '2篇报道 · 1个来源')
  assert.equal(eventCoverage({ sources: 2 }), '—篇报道 · 2个来源')
})

test('only groups containing multiple current events are proposed merges', () => {
  assert.equal(mergeGroups(preview).length, 1)
  assert.equal(mergeGroups({ groups: [{ articles: [{ currentEventId: 1 }, { currentEventId: '1' }] }] }).length, 0)
  assert.equal(mergeGroups({ groups: [{ articles: [{ title: 'missing ids' }, { title: 'missing ids' }] }] }).length, 0)
})

test('apply is blocked without a successful explicit preview and actual merge groups', () => {
  assert.equal(canApplyPreview(preview), true)
  for (const changed of [
    { status: 'RUNNING' }, { status: 'FAILED' }, { dryRun: false }, { snapshotHash: '' },
    { groups: [] }, { groups: undefined }, { id: undefined },
  ]) assert.equal(canApplyPreview({ ...preview, ...changed }), false)
  assert.equal(canApplyPreview({ ...preview, mergeGroups: 10, groups: [] }), false)
})

test('auth, stale snapshots, model failures and timeouts have actionable Chinese messages', () => {
  assert.match(clusteringErrorMessage(401), /登录已过期/)
  assert.match(clusteringErrorMessage(403), /没有.*权限/)
  assert.match(clusteringErrorMessage(409, '预览已过期，请重新预览'), /重新预览/)
  assert.match(clusteringErrorMessage(409, '后台忙'), /任务正在运行/)
  assert.match(clusteringErrorMessage(500, 'Model not found'), /模型暂不可用/)
  assert.match(clusteringErrorMessage(504), /超时/)
})

