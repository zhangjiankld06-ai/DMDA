package com.example.equipment.integration.workorder.sim;

import com.example.equipment.integration.workorder.WorkOrderPort;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.stereotype.Component;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulatedWorkOrderAdapterConditionTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(SimulatedWorkOrderAdapter.class);

    @Test
    void simulatedAdapterIsAConditionalSpringComponent() {
        assertNotNull(SimulatedWorkOrderAdapter.class.getAnnotation(Component.class));
    }

    @Test
    void defaultAndExplicitSimulatedModesProvideTheSinglePort() {
        contextRunner.run(context -> {
            assertTrue(context.containsBean("simulatedWorkOrderAdapter"));
            assertTrue(context.getBeansOfType(WorkOrderPort.class).size() == 1);
        });
        contextRunner.withPropertyValues("integration.workorder.mode=simulated").run(context -> {
            assertTrue(context.containsBean("simulatedWorkOrderAdapter"));
            assertTrue(context.getBeansOfType(WorkOrderPort.class).size() == 1);
        });
    }

    @Test
    void nonSimulatedModeDoesNotRegisterTheSimulatorOrConflictWithARealPort() {
        contextRunner.withPropertyValues("integration.workorder.mode=existing-web").run(context -> {
            assertFalse(context.containsBean("simulatedWorkOrderAdapter"));
            assertTrue(context.getBeansOfType(WorkOrderPort.class).isEmpty());
        });
    }
}
