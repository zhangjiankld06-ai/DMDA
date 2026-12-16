// 保存本机演示接口的原始 UTF-8 响应，不覆盖既有文件。
import assert from 'node:assert/strict';
import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';

const output = process.argv[2];
if (!output) throw new Error('指定一个空目录存放 R01 接口响应');
const origin = 'http://127.0.0.1:18162/api/';
const get = async (url, status = 200) => {
  const response = await fetch(origin + url, { redirect: 'error', signal: AbortSignal.timeout(10000) });
  assert.equal(response.status, status, url);
  const bytes = Buffer.from(await response.arrayBuffer());
  assert.doesNotMatch(bytes.toString('utf8'), /DENY_|NO_EVENT|java\.lang|jdbc:/);
  console.log(response.status, 'GET', url);
  return bytes;
};
const save = async (url, device, event) => {
  const bytes = await get(url);
  const data = JSON.parse(bytes.toString('utf8'));
  assert.equal(data.source, 'P1_DEMO');
  assert.equal(data.readOnly, true);
  assert.equal(data.equipmentId, device);
  if (event) assert.equal(data.eventId, event);
  const name = event ? 'B-' + device + '-' + event : 'A-' + device;
  await writeFile(path.join(output, name + '.json'), bytes, { flag: 'wx' });
  assert.deepEqual(await get(url), bytes, '重复读取内容不一致');
};
await mkdir(output, { recursive: true });
await save('archives/1/ledger-preview', '101');
await save('archives/2/ledger-preview', '102');
const knowledge = 'knowledge/extraction-preview?equipmentId=';
for (const event of ['EV-01', 'EV-02', 'EV-03']) {
  await save(knowledge + '101&eventId=' + event, '101', event);
}
await save(knowledge + '102&eventId=EV-01', '102', 'EV-01');
await get('archives/5/ledger-preview', 403);
await get('archives/6/ledger-preview', 404);
await get(knowledge + '105&eventId=EV-01', 403);
await get(knowledge + '101&eventId=NONE', 404);
await get(knowledge + '101', 400);
console.log('PASS 6 repeatable responses and 5 negative cases');
