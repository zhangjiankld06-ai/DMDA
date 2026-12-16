-- 独立库合成样例，禁止在业务库执行。
INSERT INTO equipment_external_mapping VALUES
 (11,101,'P1_DEMO','00001231',1),(12,102,'P1_DEMO','00001232',1),
 (13,103,'P1_DEMO','DEVICE-DEMO-001',1),(14,104,'P1_DEMO','DEVICE-DEMO-002',1),
 (15,105,'P1_DEMO','OUT-OF-SCOPE',1),(16,101,'OTHER','00001231',1);
INSERT INTO archive_device VALUES
 (1,11,'P1_DEMO','0000000000000000123','循环水泵','P-101A','公用工程一部','循环水场一线','2023.06 至今','在役'),
 (2,12,'P1_DEMO','00000000000000000000000000000123','循环水泵','P-101A','公用工程二部','循环水场二线','2014.02 – 2023.05','已退役'),
 (3,13,'P1_DEMO','DEVICE_ID_A','示例设备','TAG-DEMO-001','示例单位','示例装置',NULL,NULL),
 (4,14,'P1_DEMO','DEVICE_ID_B','示例泵','TAG-DEMO-002',NULL,NULL,NULL,NULL),
 (5,15,'P1_DEMO','OTHER_ID','未授权设备','P-101A',NULL,NULL,NULL,NULL),
 (6,16,'OTHER','0000000000000000123','另一来源','P-101A',NULL,NULL,NULL,NULL);
INSERT INTO archive_document VALUES
 (1,'P1_DEMO','DOC-01','JS-2023-001','DA-01','循环水泵技术资料','CAT_ID_01','CAT_01','01'),
 (2,'P1_DEMO','DOC-02','WH-2014-002','DA-02','泵组维护手册（通用）','CAT_ID_05','CAT_05','05'),
 (3,'P1_DEMO','DOC-03','YS-2014-011','DA-03','二线泵组验收记录','CAT_ID_04','CAT_04','04');
INSERT INTO archive_applicability VALUES (1,1),(1,2),(2,2),(2,3);
INSERT INTO attachment VALUES (31,REPEAT('a',64)),(32,REPEAT('b',64)),(33,REPEAT('c',64));
INSERT INTO archive_file_version VALUES
 (21,1,'SPEC','V1','循环水泵数据表.pdf',NULL,NULL),
 (22,1,'SPEC','V2','循环水泵数据表.pdf',31,REPEAT('a',64)),
 (23,1,'MOTOR','V1','配套电机清单.xlsx',32,REPEAT('b',64)),
 (24,2,'MANUAL','V1','泵组维护手册.pdf',NULL,NULL),
 (25,3,'ACCEPT','V1','验收参数表.xlsx',33,REPEAT('c',64));
INSERT INTO archive_parameter VALUES
 (51,1,'PUMP-Q','Q','额定流量','','m³/h','number',12,1),
 (52,1,'PUMP-H','H','额定扬程','30','m','number',12,1),
 (53,1,'PUMP-P','P','电机功率',NULL,'kW','number',12,2),
 (54,1,'PUMP-N','N','额定转速','1480','r/min','number',12,0),
 (55,2,'PUMP-Q','Q','实测流量',NULL,'m³/h','number',12,1),
 (56,2,'PUMP-P','P','电机功率',NULL,'kW','number',12,2),
 (57,3,'FEATURE_ID_EMPTY','PARAM-EMPTY','示例未填参数',NULL,NULL,'text',100,NULL);
INSERT INTO archive_evidence VALUES
 (51,22,'额定流量',NULL,'第 2 页','额定流量 240 m³/h','m³/h'),
 (52,22,'额定扬程',NULL,'第 3 页','额定扬程 32 m','m'),
 (53,23,'功率',2,'电机!D8','配套功率 37 kW','kW'),
 (54,23,'转速',2,'电机!E8','额定转速 1480 r/min','r/min'),
 (55,25,'Q',1,'验收!C6','实测流量 180 m³/h','m³/h');
INSERT INTO recognition_result VALUES
 (41,31,'pending','{"额定流量":"240","额定扬程":32}','{"额定流量":0.96,"额定扬程":0.72}'),
 (42,32,'confirmed','[{"功率":999},{"功率":37,"转速":1480}]','[{"功率":1},{"转速":0.99}]'),
 (43,33,'pending','[{"Q":180}]','[{"Q":0.79}]');
INSERT INTO archive_maintenance VALUES (1,'WB-001','已完工'),(4,'WB-DEMO-001','示例状态');
INSERT INTO archive_consumption VALUES (1,1,'WB-001',NULL,'机械密封',1,'套'),(2,4,'WB-DEMO-001','MAT-DEMO-001','示例备件',1,'件');
INSERT INTO archive_bom_component VALUES (1,1,'BOM-01','C-01','密封组件');
INSERT INTO archive_bom_material VALUES (1,1, '000017','密封圈',2,'件');
