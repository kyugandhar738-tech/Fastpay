package com.thirdprd.payment.provider.simulation;

import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.exception.BusinessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin/simulations")
public class ProviderSimulationController {

    private final ProviderSimulationService simulationService;

    public ProviderSimulationController(ProviderSimulationService simulationService) {
        this.simulationService = simulationService;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getSimulations() {
        return ResponseEntity.ok(ApiResponse.success(simulationService.getAllSimulations()));
    }

    @PostMapping("/{providerCode}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateSimulation(
            @PathVariable String providerCode,
            @RequestBody Map<String, Object> body) {

        SimulationMode mode = null;
        if (body.containsKey("simulationMode") && body.get("simulationMode") != null) {
            String rawMode = String.valueOf(body.get("simulationMode")).trim().toUpperCase();
            try {
                mode = SimulationMode.valueOf(rawMode);
            } catch (IllegalArgumentException e) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "Invalid simulationMode: " + body.get("simulationMode"));
            }
        }

        Integer latencyMs = null;
        if (body.containsKey("injectedLatencyMs") && body.get("injectedLatencyMs") != null) {
            Object lat = body.get("injectedLatencyMs");
            if (lat instanceof Number num) {
                latencyMs = num.intValue();
            } else {
                try {
                    latencyMs = Integer.parseInt(String.valueOf(lat).trim());
                } catch (NumberFormatException e) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "Invalid numeric value for injectedLatencyMs");
                }
            }
        }

        Boolean healthy = null;
        if (body.containsKey("healthy") && body.get("healthy") != null) {
            Object h = body.get("healthy");
            if (h instanceof Boolean bool) {
                healthy = bool;
            } else {
                String rawBool = String.valueOf(h).trim().toLowerCase();
                if ("true".equals(rawBool) || "false".equals(rawBool)) {
                    healthy = Boolean.parseBoolean(rawBool);
                } else {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "Invalid boolean value for healthy");
                }
            }
        }

        Map<String, Object> updated = simulationService.updateSimulation(providerCode, mode, latencyMs, healthy);
        return ResponseEntity.ok(ApiResponse.success(updated));
    }

    @PostMapping("/reset")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resetAllSimulations() {
        simulationService.resetAll();
        return ResponseEntity.ok(ApiResponse.success(Map.of("message", "All provider simulations reset to NORMAL")));
    }
}
