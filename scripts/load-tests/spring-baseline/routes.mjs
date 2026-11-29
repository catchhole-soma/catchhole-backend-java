const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const tokenFields = ['grantedTokens', 'usedTokens', 'reservedTokens', 'remainingTokens'];
const progressFields = ['pendingComparisonCount', 'processingComparisonCount', 'tokenInterruptedComparisonCount'];
const sections = ['profile', 'stats', 'skills', 'items', 'statuses'];

export function accountInputs(input, tokenFile, targetVUs = 20) {
  const fixtures = Array.isArray(input) ? input : [input];
  const tokens = tokenFile.trim().split(/\r?\n/).map(token => token.trim());
  if ((Array.isArray(input) && fixtures.length !== targetVUs) || tokens.length !== fixtures.length ||
      tokens.some(token => !token) || new Set(tokens).size !== fixtures.length) {
    throw Error('Invalid account pool size or duplicate token');
  }
  const members = new Set();
  const works = new Set();
  return fixtures.map((fixture, index) => {
    validateFixture(fixture);
    const work = fixture.workId.toLowerCase();
    if (members.has(fixture.memberId) || works.has(work)) throw Error('Duplicate member or work');
    members.add(fixture.memberId);
    works.add(work);
    return {slot:index + 1, fixture, token:tokens[index]};
  });
}

function validateFixture(f) {
  const ids = ['workId', 'batchId', 'bookId', 'characterId', 'worldSettingId', 'episodeId',
    'settingCandidateId', 'worldCandidateId', 'relationshipCandidateId', 'characterFactId'];
  for (const key of ids) if (!uuid.test(f[key])) throw Error('Invalid fixture field: ' + key);
  for (const key of ['memberId','workCount','episodeCount','nodeCount','edgeCount','bookBytes']) {
    if (!Number.isSafeInteger(f[key]) || f[key] <= 0) throw Error('Invalid fixture field: ' + key);
  }
  if (!Array.isArray(f.jobIds) || f.jobIds.length !== 2 || new Set(f.jobIds).size !== 2 ||
      !f.jobIds.every(id => uuid.test(id))) throw Error('Expected two distinct fixture jobs');
  if (!/^[a-f0-9]{64}$/.test(f.bookHash)) throw Error('Invalid fixture book hash');
  if (!tokenFields.every(k => Number.isFinite(f.tokenAmounts?.[k]))) throw Error('Invalid token amounts');
  if (!progressFields.every(k => Number.isSafeInteger(f.worldProgress?.[k]) && f.worldProgress[k] >= 0)) {
    throw Error('Invalid world progress counts');
  }
  for (const k of ['worldPropertyName','worldPropertyValue']) {
    if (typeof f[k] !== 'string' || !f[k].trim()) throw Error('Missing fixture property: ' + k);
  }
}

function hasId(list, id) {
  return Array.isArray(list) && list.some(item => item?.id === id);
}

function candidatePage(data, batchId, candidateId) {
  return data.batchId === batchId && data.groups?.page === 0 &&
    data.groups?.size === 20 && data.groups.content.some(g => hasId(g.candidates, candidateId));
}

// The descriptors also drive the sanitized result names and the deterministic request rotation.
export function makeRoutes(f, hash, byteLength = text => new TextEncoder().encode(text).length) {
  validateFixture(f);
  const batch = '?batchId=' + f.batchId;
  const page = '&page=0&size=20';
  const args = {workId:f.workId, settingBookId:f.bookId, characterId:f.characterId,
    analysisJobId:f.jobIds[0], worldSettingId:f.worldSettingId};
  function route(name, weight, template, query, verify) {
    const path = template.replace(/^W/, '/works/{workId}').replace(/\{(\w+)\}/g, (_, key) => args[key]);
    return {name, weight, template, path:'/api/v1' + path + query, verify};
  }
  return [
    route('job_progress',127,'W/analysis-jobs/progress','?analysisJobIds=' + f.jobIds.join(','),
      d => Array.isArray(d) && d.length === 2 && d.every((job,i) => job.id === f.jobIds[i] && job.status === 'SUCCEEDED')),
    route('world_progress',127,'W/world-setting-candidates/progress',batch,
      d => progressFields.every(k => d[k] === f.worldProgress[k])),
    route('token_usage',90,'/ai-token-usages/me','',d => tokenFields.every(k => d[k] === f.tokenAmounts[k])),
    route('payment_access',84,'/payment-reviews/access','',d => d.allowed === false),
    route('setting_book',82,'W/setting-books/{settingBookId}','',
      d => d.id === f.bookId && d.workId === f.workId && typeof d.content === 'string' &&
        byteLength(d.content) === f.bookBytes && hash(d.content) === f.bookHash),
    route('setting_candidates',79,'W/setting-candidates',batch + page,d => candidatePage(d,f.batchId,f.settingCandidateId)),
    route('works',65,'/works','',d => d.length === f.workCount && hasId(d,f.workId)),
    route('world_candidates',60,'W/world-setting-candidates',batch + page,d => candidatePage(d,f.batchId,f.worldCandidateId)),
    route('member',51,'/auth/me','',d => d.id === f.memberId),
    route('batches',44,'W/analysis-jobs/batches','?page=0&size=10&kind=ALL',
      d => d.page === 0 && d.size === 10 && d.content.some(item => item.batchId === f.batchId)),
    route('episodes',43,'W/episodes','',d => d.length === f.episodeCount && hasId(d,f.episodeId)),
    route('characters',41,'W/characters','?page=0&size=24',d => d.page === 0 && d.size === 24 && hasId(d.content,f.characterId)),
    route('job',36,'W/analysis-jobs/{analysisJobId}','',d => d.id === f.jobIds[0] && d.workId === f.workId && d.status === 'SUCCEEDED'),
    route('character',26,'W/characters/{characterId}','',d => d.id === f.characterId &&
      sections.some(section => d[section]?.some(s => s.characterFactId === f.characterFactId))),
    route('work',22,'W','',d => d.id === f.workId),
    route('world_setting',13,'W/world-settings/{worldSettingId}','',d => d.id === f.worldSettingId && d.workId === f.workId &&
      d.properties.some(p => p.settingName === f.worldPropertyName && p.value === f.worldPropertyValue)),
    route('relationship_candidates',5,'W/relationship-candidates','?page=0&size=20',
      d => d.page === 0 && d.size === 20 && hasId(d.content,f.relationshipCandidateId)),
    route('family_tree',5,'W/family-tree/explore','?includeHistorical=false',d => d.selectionRequired === false &&
      d.totalNodeCount === f.nodeCount && d.totalEdgeCount === f.edgeCount && Array.isArray(d.graph.nodes) &&
      Array.isArray(d.graph.edges) && d.graph.nodes.length === f.nodeCount && d.graph.edges.length === f.edgeCount),
  ];
}

export function selectRoutes(routes, mix = 'all') {
  if (mix === 'all') return routes;
  if (mix === 'remaining-11') {
    const included = new Set(['job_progress', 'world_progress', 'token_usage', 'payment_access',
      'world_candidates', 'batches', 'episodes', 'characters', 'job', 'work', 'world_setting']);
    return routes.filter(route => included.has(route.name));
  }
  if (mix !== 'without-relationships') throw Error('Unknown route mix');
  return routes.filter(route => route.name !== 'relationship_candidates' && route.name !== 'family_tree');
}

export function makeSchedule(routes) {
  const slots = [];
  routes.forEach((route, index) => {
    for (let j = 0; j < route.weight; j++) slots.push({position:(j + 0.5) / route.weight, index, route});
  });
  return slots.sort((a,b) => a.position - b.position || a.index - b.index).map(s => s.route);
}

export function validResponse(route, status, payload) {
  if (status !== 200 || payload?.success !== true || payload.data == null) return false;
  try { return route.verify(payload.data) === true; } catch { return false; }
}
