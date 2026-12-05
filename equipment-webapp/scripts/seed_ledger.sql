-- ============================================================
-- 智能台账生成智能体 · 种子数据（模板 + 规则库）
-- ============================================================
USE equipment_db;

-- 清空重灌（幂等）
DELETE FROM ledger_rule WHERE template_code IN ('SBZSJ-02','YWJC-DSB-03');
DELETE FROM ledger_template WHERE template_code IN ('SBZSJ-02','YWJC-DSB-03');

INSERT INTO ledger_template (template_code, template_name, field_count, description, fields_json) VALUES
('SBZSJ-02','设备主数据初始化模板',38,'设备完整性平台设备主数据台账，38 个标准字段',
'[{"cn":"ERP设备编码","en":"erpCode","required":false},{"cn":"设备编码","en":"equipmentCode","required":true},{"cn":"设备名称","en":"equipmentName","required":true},{"cn":"设备专业","en":"specialty","required":true},{"cn":"设备位号","en":"tagNumber","required":true},{"cn":"设备等级","en":"grade","required":true},{"cn":"设备分类编码","en":"categoryCode","required":false},{"cn":"功能位置编码","en":"funcLocationCode","required":false},{"cn":"计划员组编码","en":"plannerGroupCode","required":false},{"cn":"设备状态","en":"status","required":true},{"cn":"设备技术状态","en":"techStatus","required":false},{"cn":"特种设备","en":"isSpecial","required":false},{"cn":"高危泵","en":"isHighRiskPump","required":false},{"cn":"公司代码","en":"companyCode","required":true},{"cn":"成本中心编码","en":"costCenterCode","required":false},{"cn":"上一级设备编码","en":"parentCode","required":false},{"cn":"重量","en":"weight","required":false},{"cn":"重量单位","en":"weightUnit","required":false},{"cn":"尺寸大小","en":"dimension","required":false},{"cn":"投入运行日期","en":"commissionDate","required":false},{"cn":"购置金额","en":"purchaseAmount","required":false},{"cn":"购置日期","en":"purchaseDate","required":false},{"cn":"制造商","en":"manufacturer","required":false},{"cn":"制造商国家","en":"manufacturerCountry","required":false},{"cn":"规格型号","en":"specModel","required":false},{"cn":"制造年","en":"manufactureYear","required":false},{"cn":"制造月","en":"manufactureMonth","required":false},{"cn":"出厂编号","en":"factoryNumber","required":false},{"cn":"销售商","en":"seller","required":false},{"cn":"资产编码","en":"assetCode","required":false},{"cn":"折旧年限","en":"depreciationYears","required":false},{"cn":"维修单位编码","en":"repairUnitCode","required":false},{"cn":"WBS编码","en":"wbsCode","required":false},{"cn":"安装日期","en":"installDate","required":false},{"cn":"安装地点","en":"installLocation","required":false},{"cn":"安装单位","en":"installUnit","required":false},{"cn":"工厂区域编码","en":"plantAreaCode","required":false},{"cn":"设计单位","en":"designUnit","required":false}]'),
('YWJC-DSB-03','动设备润滑台账',12,'动设备润滑五定台账，12 个标准字段',
'[{"cn":"设备编码","en":"equipmentCode","required":true},{"cn":"设备名称","en":"equipmentName","required":true},{"cn":"润滑部位","en":"lubePoint","required":true},{"cn":"润滑方式","en":"lubeMethod","required":false},{"cn":"润滑油品","en":"lubeOil","required":true},{"cn":"加油周期","en":"lubeCycle","required":false},{"cn":"加油量","en":"lubeAmount","required":false},{"cn":"责任人","en":"owner","required":false},{"cn":"设备位号","en":"tagNumber","required":false},{"cn":"设备专业","en":"specialty","required":false},{"cn":"设备状态","en":"status","required":false},{"cn":"备注","en":"remark","required":false}]');

-- ---------- SBZSJ-02 规则（35 条）----------
INSERT INTO ledger_rule (template_code, field_name, rule_type, rule_param, severity, message) VALUES
('SBZSJ-02','设备编码','required',NULL,'严重','设备编码为必填项，不能为空'),
('SBZSJ-02','设备编码','length','40','一般','设备编码长度不能超过 40 个字符'),
('SBZSJ-02','设备编码','regex','^[0-9A-Za-z\\-_]+$','一般','设备编码只能包含数字、字母、下划线、短横线'),
('SBZSJ-02','设备编码','duplicate',NULL,'严重','设备编码重复，同一编码只能出现一次'),
('SBZSJ-02','设备名称','required',NULL,'严重','设备名称为必填项，不能为空'),
('SBZSJ-02','设备名称','length','120','一般','设备名称长度不能超过 120 个字符'),
('SBZSJ-02','设备专业','required',NULL,'严重','设备专业为必填项'),
('SBZSJ-02','设备专业','dict','动设备,静设备,电气设备,仪表设备,其他','一般','设备专业必须是：动设备/静设备/电气设备/仪表设备/其他'),
('SBZSJ-02','设备位号','required',NULL,'严重','设备位号为必填项'),
('SBZSJ-02','设备位号','length','40','一般','设备位号长度不能超过 40 个字符'),
('SBZSJ-02','设备位号','duplicate','funcLocationCode','严重','同一功能位置下设备位号重复'),
('SBZSJ-02','设备等级','required',NULL,'严重','设备等级为必填项'),
('SBZSJ-02','设备等级','dict','A,B,C','一般','设备等级只能是 A/B/C'),
('SBZSJ-02','设备状态','required',NULL,'严重','设备状态为必填项'),
('SBZSJ-02','设备状态','dict','在用,停用,闲置,待报废,备用','一般','设备状态必须是：在用/停用/闲置/待报废/备用'),
('SBZSJ-02','设备技术状态','dict','完好,带病运行,待修','改进建议','设备技术状态建议填：完好/带病运行/待修'),
('SBZSJ-02','特种设备','dict','是,否','一般','特种设备只能填 是 或 否'),
('SBZSJ-02','高危泵','dict','是,否','一般','高危泵只能填 是 或 否'),
('SBZSJ-02','公司代码','required',NULL,'严重','公司代码为必填项'),
('SBZSJ-02','公司代码','length','4','严重','公司代码必须为 4 位'),
('SBZSJ-02','公司代码','regex','^[0-9A-Z]{4}$','严重','公司代码只能由 4 位数字或大写字母组成'),
('SBZSJ-02','成本中心编码','regex','^[0-9A-Z]{6,12}$','改进建议','成本中心编码建议为 6-12 位数字或大写字母'),
('SBZSJ-02','投入运行日期','type','date','一般','投入运行日期必须是合法日期（YYYY-MM-DD）'),
('SBZSJ-02','购置日期','type','date','一般','购置日期必须是合法日期（YYYY-MM-DD）'),
('SBZSJ-02','安装日期','type','date','一般','安装日期必须是合法日期（YYYY-MM-DD）'),
('SBZSJ-02','购置金额','type','number','一般','购置金额必须是数值'),
('SBZSJ-02','购置金额','range','0,1000000000','改进建议','购置金额应在 0-10 亿元之间'),
('SBZSJ-02','重量','type','number','一般','重量必须是数值'),
('SBZSJ-02','重量单位','dict','KG,T,G','改进建议','重量单位建议填 KG/T/G'),
('SBZSJ-02','制造年','type','integer','一般','制造年必须是整数年份'),
('SBZSJ-02','制造年','range','1900,2100','一般','制造年应在 1900-2100 之间'),
('SBZSJ-02','制造月','type','integer','一般','制造月必须是整数'),
('SBZSJ-02','制造月','range','1,12','一般','制造月应在 1-12 之间'),
('SBZSJ-02','折旧年限','type','integer','一般','折旧年限必须是整数'),
('SBZSJ-02','折旧年限','range','1,50','改进建议','折旧年限建议在 1-50 年之间'),
('SBZSJ-02','制造年','date_order','purchaseDate','一般','制造年份不能晚于购置日期'),
('SBZSJ-02','购置日期','date_order','commissionDate','一般','购置日期不能晚于投入运行日期');

-- ---------- YWJC-DSB-03 规则（6 条）----------
INSERT INTO ledger_rule (template_code, field_name, rule_type, rule_param, severity, message) VALUES
('YWJC-DSB-03','设备编码','required',NULL,'严重','设备编码为必填项'),
('YWJC-DSB-03','设备名称','required',NULL,'严重','设备名称为必填项'),
('YWJC-DSB-03','润滑部位','required',NULL,'严重','润滑部位为必填项'),
('YWJC-DSB-03','润滑油品','required',NULL,'严重','润滑油品为必填项'),
('YWJC-DSB-03','设备编码','duplicate',NULL,'严重','设备编码重复'),
('YWJC-DSB-03','润滑方式','dict','手工加油,油枪,油杯,集中润滑,油浴,飞溅','改进建议','润滑方式建议使用标准字典值');

SELECT template_code, template_name, field_count FROM ledger_template;
SELECT template_code, COUNT(*) AS rule_count FROM ledger_rule GROUP BY template_code;
