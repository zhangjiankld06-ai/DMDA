import sample from './samples.js';

const active = '0000000000000000123';
const retired = '00000000000000000000000000000123';
const { device, workBill, document: drawing } = sample;

// ID、编码、位号始终按原字符串处理。设备表中的 equipmentName 表示装置。
function pump(id, code, org, unit, period, status) {
  return {
    id, deviceCode: code, deviceName: '循环水泵', deviceTagNo: 'P-101A',
    orgName: org, equipmentName: unit, period, deviceStatusName: status,
    fkDeviceClassId: 'PUMP', source: 'local', origin: '模拟设备',
  };
}

export const devices = [
  pump(active, '00001231', '公用工程一部', '循环水场一线', '2023.06 至今', '在役'),
  pump(retired, '00001232', '公用工程二部', '循环水场二线', '2014.02 – 2023.05', '已退役'),
  { ...device, source: 'demo', origin: '脱敏样例' },
  {
    id: workBill.fkDeviceId, deviceName: workBill.deviceName, deviceCode: workBill.deviceCode,
    deviceTagNo: workBill.deviceTagNo, source: 'demo', origin: '脱敏工单样例',
  },
];

export const deviceKey = d => JSON.stringify([d.source, d.id]);
export function searchDevices(query) {
  const keyword = query.trim().toLowerCase();
  return devices.filter(d => [d.deviceName, d.deviceCode, d.deviceTagNo]
    .some(value => value.toLowerCase().includes(keyword)));
}

export const categories = [
  '设备图纸或说明书', '设计选型', '采购制造', '安装调试与验收', '维护手册', '工程资料',
].map((name, i) => ({
  name, number: '0' + (i + 1),
  id: i === 0 ? drawing.fkAttachCatalogId : 'LOCAL-CAT-0' + (i + 1),
  code: i === 0 ? drawing.catalogCode : 'LOCAL-0' + (i + 1),
}));

const documents = [
  { id: 'P1-01', name: '循环水泵技术资料', category: categories[0].id, code: 'JS-2023-001' },
  { id: 'P1-02', name: '循环水泵维护手册（通用）', category: categories[4].id, code: 'WH-2014-002' },
  { id: 'P1-03', name: '二线泵组验收记录', category: categories[3].id, code: 'YS-2014-011' },
  { id: drawing.id, name: drawing.attachUnionName, category: drawing.fkAttachCatalogId,
    code: drawing.attachUnionCode, archiveNo: drawing.attachCode },
];

// 仅此脱敏包中的已核对别名，严禁按位号、名称或相同编码自动挂接。
const alias = new Map([['DEVICE_ID_001', 'DEVICE_ID_A']]);
const links = [
  { source: 'local', device: active, doc: 'P1-01' },
  { source: 'local', device: active, doc: 'P1-02' },
  { source: 'local', device: retired, doc: 'P1-02' },
  { source: 'local', device: retired, doc: 'P1-03' },
  ...drawing.selectedDevices.map(d => ({
    source: 'demo', device: alias.get(d.fkDeviceId), doc: d.fkJcAttachGroupId, originalId: d.fkDeviceId,
  })),
];

const attachments = [
  { id: 'spec', name: '循环水泵数据表.pdf', doc: 'P1-01' },
  { id: 'motor', name: '配套电机清单.xlsx', doc: 'P1-01' },
  { id: 'manual', name: '泵组维护手册.pdf', doc: 'P1-02' },
  { id: 'acceptance', name: '验收参数表.xlsx', doc: 'P1-03' },
  ...sample.attachments.map(f => ({ id: f.id, name: f.name, doc: f.attachGroupId })),
];

// 交接样例未提供原件与历史版本。以下为本地模拟的版本及原文片段。
const versions = [
  { file: 'spec', rev: 'V1', excerpts: { '第 2 页': '初版设计流量 220 m³/h，扬程 30 m。' } },
  { file: 'spec', rev: 'V2', excerpts: {
    '第 2 页': '额定流量 240 m³/h，介质为循环水。', '第 3 页': '额定扬程 32 m，单级离心泵。',
  } },
  { file: 'motor', rev: 'V1', excerpts: { '电机!D8': '配套功率 37 kW', '电机!E8': '额定转速 1480 r/min' } },
  { file: 'manual', rev: 'V1', excerpts: { '第 9 页': '累计运行 2000 h 后检查轴承。' } },
  { file: 'acceptance', rev: 'V1', excerpts: { '验收!C6': '实测流量 180 m³/h' } },
  { file: 'FILE_ID_001', rev: 'V1', excerpts: { '第 1 页': '示例数值参数 123.46，单位未标明。' } },
];

export function documentsFor(d) {
  return links.filter(l => l.source === d.source && l.device === d.id).map(l => ({
    ...documents.find(doc => doc.id === l.doc),
    originalId: l.originalId,
    applicable: links.filter(other => other.doc === l.doc && other.source === l.source)
      .map(other => devices.find(row => row.id === other.device && row.source === other.source).deviceCode),
    files: attachments.filter(f => f.doc === l.doc)
      .map(f => ({ ...f, versions: versions.filter(v => v.file === f.id) })),
  }));
}

function feature(code, name, value, unit, digits) {
  return { fkTechnologyFeatureId: 'local-' + code, technologyFeatureCode: code, technologyFeatureName: name,
    parameterValue: value, meteringUnitName: unit, decimalDigit: digits, length: 12, numeric: true };
}
const flow = feature('Q', '额定流量', '', 'm³/h', 1);
const datasets = {
  [active]: {
    features: [flow, feature('H', '额定扬程', '30', 'm', 1), feature('P', '电机功率', '', 'kW', 2),
      feature('N', '额定转速', '1480', 'r/min', 0)],
    recognition: {
      fields: { Q: '240', H: '32', P: '37', N: '1480' },
      fieldConfidence: { Q: 0.96, H: 0.72, N: 0.99 }, lowConfidenceThreshold: 0.8,
      evidence: { Q: ['spec', 'V2', '第 2 页'], H: ['spec', 'V2', '第 3 页'],
        P: ['motor', 'V1', '电机!D8'], N: ['motor', 'V1', '电机!E8'] },
    },
  },
  [retired]: {
    features: [flow, feature('P', '电机功率', '', 'kW', 2)],
    recognition: { fields: { Q: '180' }, fieldConfidence: { Q: 0.79 }, evidence: { Q: ['acceptance', 'V1', '验收!C6'] } },
  },
  [device.id]: {
    features: sample.features.filter(f => f.fkDeviceId === device.id), template: sample.template,
    recognition: { fields: { 'PARAM-NUM': '123.46' }, fieldConfidence: {},
      evidence: { 'PARAM-NUM': ['FILE_ID_001', 'V1', '第 1 页'] } },
  },
};

export function datasetFor(d) {
  if (!devices.some(item => deviceKey(item) === deviceKey(d))) return null;
  return datasets[d.id];
}

export function historyFor(d) {
  if (d.source !== 'demo' || workBill.fkDeviceId !== d.id) return [];
  const part = sample.replacement;
  return [{ ...workBill, parts: part.workBillNo === workBill.workBillNo ? [part] : [] }];
}

// BOM 上下文来自查询条件，响应明细的 fkDeviceBomId 为空。与设备资料分开。
export const independentBom = {
  ...sample.testBom, components: sample.testComponents.map(c => ({
    ...c, detailList: c.detailList.filter(row => row.fkDeviceBomCompId === c.id),
  })),
};
