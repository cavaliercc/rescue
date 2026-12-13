package com.rescue.agent;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class OrderSimulationVehicleTest {

    @Test
    void usesTheRescueVehicleThePlatformDispatched() {
        Map<String, Object> task = new HashMap<>();
        task.put("dispatchVehId", 879);
        task.put("dispatchVehNo", "苏A88888");
        assertArrayEquals(new String[]{"879", "苏A88888"}, OrderSimulation.dispatchedVehicle(task, "873"));
    }

    @Test
    void fallsBackToThePlannedVehicleWithoutAPlate() {
        assertArrayEquals(new String[]{"873", ""}, OrderSimulation.dispatchedVehicle(null, "873"));
        Map<String, Object> noVeh = new HashMap<>();
        noVeh.put("dispatchVehId", 0);
        noVeh.put("dispatchVehNo", "");
        assertArrayEquals(new String[]{"873", ""}, OrderSimulation.dispatchedVehicle(noVeh, "873"));
        assertArrayEquals(new String[]{"", ""}, OrderSimulation.dispatchedVehicle(noVeh, ""));
    }
}
