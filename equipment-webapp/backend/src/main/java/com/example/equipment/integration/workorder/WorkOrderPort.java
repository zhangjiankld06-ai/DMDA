package com.example.equipment.integration.workorder;

import com.example.equipment.integration.workorder.dto.CreateWorkOrderRequest;
import com.example.equipment.integration.workorder.dto.TransitionWorkOrderRequest;
import com.example.equipment.integration.workorder.dto.WorkOrderQuery;
import com.example.equipment.integration.workorder.dto.WorkOrderResult;
import com.example.equipment.integration.workorder.dto.WorkOrderView;

import java.util.List;

public interface WorkOrderPort {

    List<WorkOrderView> query(WorkOrderQuery criteria);

    WorkOrderView get(String externalWorkOrderId);

    WorkOrderResult create(CreateWorkOrderRequest request);

    WorkOrderResult accept(TransitionWorkOrderRequest request);

    WorkOrderResult progress(TransitionWorkOrderRequest request);

    WorkOrderResult complete(TransitionWorkOrderRequest request);

    WorkOrderResult close(TransitionWorkOrderRequest request);
}
