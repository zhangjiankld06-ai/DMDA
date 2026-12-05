/**
 * 模糊匹配：输入按空格拆成多个关键词，每个关键词都要在目标文本里出现（不分大小写）。
 * 例：输入 "ywjc 检修" 可匹配 "YWJC-JX-02 检维修历史记录（非工单版） ..."；
 *     输入 "sbzsj 02" 匹配 SBZSJ-02 但不匹配 SBZSJ-01。
 * 纯前端工具函数，不依赖 antd，便于单独测试。
 */
export function matchFuzzy(input, text) {
  const hay = String(text ?? '').toLowerCase();
  return tokenize(input).every((k) => hay.includes(k));
}

/** 把搜索框输入拆成关键词：按空白拆分、去空、转小写 */
export function tokenize(input) {
  return String(input ?? '').trim().toLowerCase().split(/\s+/).filter(Boolean);
}
