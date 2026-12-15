// 2026-12-15 交接包代表行。仅 testBom 和 testComponents 来自独立测试环境。
export default {
  "device": {
    "id": "DEVICE_ID_A",
    "deviceCode": "DEVICE-DEMO-001",
    "deviceName": "示例设备",
    "deviceTagNo": "TAG-DEMO-001",
    "erpCode": "ERP-DEMO-001",
    "fkOrgId": "ORG_ID_001",
    "orgCode": "ORG_DEMO",
    "orgName": "示例单位",
    "fkEquipmentId": "UNIT_ID_001",
    "equipmentCode": "UNIT-DEMO-001",
    "equipmentName": "示例装置",
    "fkDeviceClassId": "CLASS_ID_A",
    "classCode": "070599",
    "className": "示例分类",
    "deviceKindCode": "KIND_DEMO",
    "deviceKindName": "示例种类",
    "deviceGrade": "GRADE_ID_DEMO",
    "deviceGradeCode": "GRADE_CODE_DEMO",
    "deviceGradeName": "示例等级",
    "deviceStatus": "STATUS_ID_DEMO",
    "deviceStatusCode": "STATUS_CODE_DEMO",
    "deviceStatusName": "示例状态",
    "functionSpotCode": "FUNC-DEMO-001",
    "functionSpotName": "示例功能位置",
    "fkPlanUserGroupId": "PLANNER_GROUP_ID_001",
    "planUserGroupCode": "GROUP_DEMO"
  },
  "features": [
    {
      "id": "FEATURE_ID_EMPTY",
      "fkDeviceId": "DEVICE_ID_A",
      "fkTechnologyFeatureId": "FEATURE_ID_EMPTY",
      "technologyFeatureCode": "PARAM-EMPTY",
      "technologyFeatureName": "示例未填参数",
      "parameterValue": "",
      "dataType": 2,
      "length": 100.0,
      "decimalDigit": null,
      "meteringUnitName": ""
    },
    {
      "id": "FEATURE_ID_NUMERIC",
      "fkDeviceId": "DEVICE_ID_A",
      "fkTechnologyFeatureId": "FEATURE_ID_NUMERIC",
      "technologyFeatureCode": "PARAM-NUM",
      "technologyFeatureName": "示例数值参数",
      "parameterValue": "123.45",
      "dataType": 2,
      "length": 100.0,
      "decimalDigit": 5,
      "meteringUnitName": ""
    }
  ],
  "template": [
    {
      "id": "CLASS_FEATURE_LINK_ID_001",
      "fkDeviceClassId": "CLASS_ID_A",
      "fkTechnologyFeatureId": "FEATURE_ID_NUMERIC",
      "technologyFeatureCode": "PARAM-NUM",
      "technologyFeatureName": "示例数值参数",
      "dataType": 2,
      "length": 100.0,
      "decimalDigit": 5,
      "meteringUnit": "UNIT_CODE_DEMO",
      "meteringUnitName": null,
      "isDisabled": 0,
      "isDeleted": 0
    }
  ],
  "document": {
    "id": "DOC_GROUP_ID_001",
    "fkAttachCatalogId": "CATALOG_ID_001",
    "catalogCode": "CATALOG_01",
    "attachCode": "ARCHIVE-DEMO-001",
    "attachUnionCode": "DOC-DEMO-001",
    "attachUnionName": "示例设备图纸",
    "permissionType": 0,
    "isSpecifiedDevice": 1,
    "selectedDevices": [
      {
        "id": "DOC_DEVICE_LINK_ID_001",
        "fkJcAttachGroupId": "DOC_GROUP_ID_001",
        "fkDeviceId": "DEVICE_ID_001",
        "orgName": "示例单位",
        "equipmentName": "示例装置",
        "deviceCode": "DEVICE-DEMO-001",
        "deviceName": "示例设备",
        "className": "示例分类",
        "deviceKindName": "示例种类",
        "deviceTagNo": "TAG-DEMO-001",
        "createDate": "2026-01-01",
        "modifyDate": null
      }
    ],
    "catalogName": "示例目录"
  },
  "attachments": [
    {
      "id": "FILE_ID_001",
      "name": "drawing-demo.pdf",
      "attachGroupId": "DOC_GROUP_ID_001",
      "size": 123456
    }
  ],
  "workBill": {
    "id": "WORKBILL_ID_001",
    "workBillCode": "BILL_TYPE_DEMO",
    "workBillNo": "WB-DEMO-001",
    "fkDeviceId": "DEVICE_ID_B",
    "deviceCode": "DEVICE-DEMO-002",
    "deviceName": "示例泵",
    "deviceTagNo": "TAG-DEMO-002",
    "state": 7,
    "stateString": "示例状态"
  },
  "replacement": {
    "workBillNo": "WB-DEMO-001",
    "materialCode": "MAT-DEMO-001",
    "materialName": "示例备件",
    "specification": "示例规格",
    "surfaces": "示例材质",
    "materialGroup": "MAT-GROUP-DEMO",
    "materialUnit": "UNIT_DEMO",
    "consumption": 1,
    "rowId": "REPLACE_ROW_ID_001"
  },
  "testBom": {
    "id": "BOM_ID_A",
    "deviceCode": "DEVICE-DEMO-BOM",
    "deviceName": "示例设备",
    "deviceTagNo": "TAG-DEMO-BOM",
    "fkDeviceId": null,
    "fkEquipmentId": "UNIT_ID_DEMO",
    "equipmentCode": "UNIT-DEMO",
    "equipmentName": "示例装置",
    "fkFunctionSpotId": "FUNC_ID_DEMO",
    "functionSpotCode": "FUNC-DEMO",
    "functionSpotName": "示例功能位置",
    "fkDeviceClassId": "CLASS_ID_DEMO",
    "classCode": "CLASS-DEMO",
    "className": "示例分类",
    "isDeviceBom": null,
    "bomIsDisabled": null,
    "isDisabled": 0,
    "isDeleted": 0
  },
  "testComponents": [
    {
      "id": "COMPONENT_ID_001",
      "fkDeviceBomId": null,
      "componentName": "示例部件",
      "componentSpec": "示例规格",
      "componentTexture": "示例材质",
      "componentNum": 1,
      "disOrder": 1,
      "detailList": [
        {
          "id": "BOM_DETAIL_ID_001",
          "fkDeviceBomCompId": "COMPONENT_ID_001",
          "fkDeviceBomId": null,
          "fkMaterialId": "MATERIAL_ID_001",
          "materialCode": "MAT-DEMO-001",
          "materialName": "示例物料",
          "specification": "示例规格",
          "material": "示例材质",
          "materialGroupName": "示例物料组",
          "meteringUnitName": "示例单位",
          "amount": 1,
          "changeCycle": null,
          "stockAmount": 0.0,
          "averagePrice": null,
          "quotaAmount": null,
          "isDisabled": null,
          "isDeleted": null
        }
      ]
    }
  ]
};
