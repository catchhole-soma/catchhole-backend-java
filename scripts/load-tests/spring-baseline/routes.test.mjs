import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { accountInputs, makeRoutes, makeSchedule, selectRoutes, validResponse } from './routes.mjs';

const f = JSON.parse(readFileSync(new URL('./fixture.example.json', import.meta.url)));
const routes = makeRoutes(f, text => createHash('sha256').update(text).digest('hex'));

for (const target of [20, 50, 100]) {
  test(target + '계정은 해당 수의 고유 회원·작품·토큰으로 구성한다', () => {
    const fixtures = Array.from({length:target}, (_, i) => ({
      ...f, memberId:i + 1, workId:f.workId.slice(0,-3) + String(i + 1).padStart(3,'0'),
    }));
    const tokens = fixtures.map((_, i) => 'token-' + i);
    const input = accountInputs(fixtures,tokens.join('\n'),target);
    assert.equal(input.length,target);
    assert.deepEqual(input[target-1],{slot:target,fixture:fixtures[target-1],token:tokens[target-1]});
    assert.deepEqual(accountInputs(f,'one\n'),[{slot:1,fixture:f,token:'one'}]);
    assert.throws(() => accountInputs(fixtures.slice(1),tokens.slice(1).join('\n'),target));
    assert.throws(() => accountInputs(fixtures,tokens.slice(1).join('\n'),target));
    assert.throws(() => accountInputs(fixtures,Array(target).fill('one').join('\n'),target));
    for (const field of ['workId','memberId']) {
      const duplicate = fixtures.map((v,i) => i === 3 ? {...v,[field]:fixtures[0][field]} : v);
      assert.throws(() => accountInputs(duplicate,tokens.join('\n'),target));
    }
  });
}

test('6,000회 계획과 운영 선정표가 같은 경로·순서·배정을 가진다', () => {
  const spec = readFileSync(new URL('../../../docs/load-tests/2026-11-28-grafana-api-mix.md', import.meta.url), 'utf8');
  const expected = [...spec.matchAll(/^\| `([W/][^`|]*)` \| [\d.]+ \| [\d.]+ \| [\d.]+ \| (\d+) \|/gm)];
  const schedule = makeSchedule(routes);
  assert.equal(expected.length, 18);
  assert.equal(schedule.length, 1000);
  assert.equal(new Set(routes.map(r => r.name)).size, 18);
  for (const [i, [, path, slots]] of expected.entries()) {
    assert.equal(routes[i].template, path);
    assert.equal(schedule.filter(r => r === routes[i]).length * 6, Number(slots) * 6);
  }
});
test('HTTP 200만으로 빈 응답, 순서가 뒤집힌 작업, 다른 작품, 다른 본문을 통과시키지 않는다', () => {
  for (const r of routes) for (const payload of [null, {}, [], {success:true,data:{}}, {success:true,data:[]}]) {
    assert.equal(validResponse(r, 200, payload), false, r.name);
  }
  const jobs = f.jobIds.map(id => ({id, status:'SUCCEEDED'}));
  const response = data => ({success:true, data});
  assert.equal(validResponse(routes[0],200,response(jobs)),true);
  assert.equal(validResponse(routes[0],200,response([...jobs].reverse())),false);
  assert.equal(validResponse(routes[14],200,response({id:f.bookId})),false);
  assert.equal(validResponse(routes[14],200,response({id:f.workId})),true);
  assert.equal(validResponse(routes[14],503,response({id:f.workId})),false);
  assert.equal(validResponse(routes[14],0,null),false);
  assert.equal(validResponse(routes[4],200,response({id:f.bookId,workId:f.workId,content:''})),false);
  assert.equal(validResponse(routes[3],200,response({allowed:false})),true);
  assert.equal(validResponse(routes[3],200,response({allowed:true})),false);
});
test('경로 삽입, 누락 필드, 재사용 Job, 빈 관계 데이터는 호출 전에 발견한다', () => {
  for (const changes of [{workId:'../../other'}, {jobIds:[f.jobIds[0], f.jobIds[0]]}, {edgeCount:0}, {bookHash:''}, {tokenAmounts:{}}]) {
    assert.throws(() => makeRoutes({...f,...changes}, () => f.bookHash));
  }
});

test('18개 계약의 양성 예제와 경로 간 업무 데이터 혼동을 검출한다', () => {
  const group = id => ({batchId:f.batchId, groups:{page:0, size:20, content:[{candidates:[{id}]}]}});
  const page = (size, item) => ({page:0, size, content:[item]});
  const valid = [
    f.jobIds.map(id => ({id,status:'SUCCEEDED'})), f.worldProgress, f.tokenAmounts, {allowed:false},
    {workId:f.workId,id:f.bookId,content:'abc'}, group(f.settingCandidateId),
    [{id:f.workId},{id:f.bookId}],group(f.worldCandidateId),{id:f.memberId},
    page(10,{batchId:f.batchId}), [{id:f.episodeId},{id:f.episodeId}], page(24,{id:f.characterId}),
    {workId:f.workId,id:f.jobIds[0],status:'SUCCEEDED'}, {id:f.characterId,skills:[{characterFactId:f.characterFactId}]},
    {id:f.workId}, {id:f.worldSettingId,workId:f.workId,properties:[{settingName:f.worldPropertyName,value:f.worldPropertyValue}]},
    page(20,{id:f.relationshipCandidateId}),{selectionRequired:false,totalNodeCount:f.nodeCount,totalEdgeCount:f.edgeCount,
      graph:{nodes:Array(f.nodeCount).fill({}),edges:Array(f.edgeCount).fill({})}},
  ];
  for (const [i, route] of routes.entries()) {
    assert.equal(validResponse(route,200,{success:true,data:valid[i]}),true,route.name);
    assert.equal(validResponse(route,200,{success:false,data:valid[i]}),false,route.name);
  }
  assert.equal(validResponse(routes[17],200,{success:true,data:{...valid[17],graph:{nodes:[{}],edges:[{}]}}}),false);
  assert.equal(validResponse(routes[5],200,{success:true,data:valid[7]}),false);
  assert.equal(validResponse(routes[4],200,{success:true,data:{...valid[4],content:'xyz'}}),false);
});

test('관계 조회를 제외한 사전 검증과 반복 부하는 16개 경로의 원래 가중치를 쓴다', () => {
  const selected = selectRoutes(routes, 'without-relationships');
  const slots = makeSchedule(selected);
  assert.deepEqual(selected.map(r => r.name), routes.map(r => r.name).filter(
    name => !['relationship_candidates','family_tree'].includes(name)));
  assert.equal(selected.length, 16);
  assert.equal(slots.length, 990);
  for (const route of selected) assert.equal(slots.filter(r => r === route).length, route.weight);
  assert.equal(selectRoutes(routes), routes);
  assert.throws(() => selectRoutes(routes, 'unknown'));
});

test('보조 11종은 실패가 관측된 7개 경로를 제외하고 기존 가중치를 유지한다', () => {
  const selected = selectRoutes(routes, 'remaining-11');
  const excluded = ['relationship_candidates', 'family_tree', 'character', 'setting_book',
    'member', 'works', 'setting_candidates'];
  assert.deepEqual(selected.map(r => r.name), routes.filter(r => !excluded.includes(r.name)).map(r => r.name));
  const slots = makeSchedule(selected);
  assert.equal(selected.length, 11);
  assert.equal(slots.length, 687);
  for (const route of selected) assert.equal(slots.filter(r => r === route).length, route.weight);
});
