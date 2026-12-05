// 模板模糊匹配的单元测试（Node 内置测试框架，无需额外依赖）
// 用法：node --test frontend/tests/fuzzy.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { matchFuzzy, tokenize } from '../src/fuzzy.js';

const YWJC = 'ywjc-jx-02 检维修历史记录（非工单版） 业务基础数据-检修专业';
const SBZSJ = 'sbzsj-02 设备主数据初始化模板 设备数据-设备';

test('单个关键词：按编码前缀匹配，大小写不敏感', () => {
  assert.equal(matchFuzzy('YWJC', YWJC), true);
  assert.equal(matchFuzzy('ywjc', YWJC), true);
  assert.equal(matchFuzzy('ywjc', SBZSJ), false);
});

test('单个关键词：按名称、类别也能匹配', () => {
  assert.equal(matchFuzzy('检修', YWJC), true);
  assert.equal(matchFuzzy('主数据', SBZSJ), true);
});

test('多个空格分隔的关键词必须全部命中（缩小范围）', () => {
  assert.equal(matchFuzzy('sbzsj 02', SBZSJ), true);
  assert.equal(matchFuzzy('sbzsj 02', 'sbzsj-01 其他模板'), false);
  assert.equal(matchFuzzy('检修 历史', YWJC), true);
  assert.equal(matchFuzzy('检修 主数据', YWJC), false);
});

test('多余空格和首尾空格不影响结果', () => {
  assert.deepEqual(tokenize('  检修   历史  '), ['检修', '历史']);
  assert.equal(matchFuzzy('  sbzsj   02 ', SBZSJ), true);
});

test('空输入匹配全部（下拉未输入时显示所有模板）', () => {
  assert.equal(matchFuzzy('', SBZSJ), true);
  assert.equal(matchFuzzy('   ', YWJC), true);
  assert.equal(matchFuzzy(undefined, YWJC), true);
});

test('目标文本为空或 undefined 时不报错，只有空输入才匹配', () => {
  assert.equal(matchFuzzy('', undefined), true);
  assert.equal(matchFuzzy('a', undefined), false);
  assert.equal(matchFuzzy('a', ''), false);
});
