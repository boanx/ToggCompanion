package com.togg.companion.core;

/**
 * Immutable snapshot and command result for Togg TVA remote climate control
 * ({@code tr.com.togg.tva.remotecontrol.gRpcRemoteControlService}).
 */
public final class ClimateControlStatus {
    public static final double MIN_TEMP_C = 16.0;
    public static final double MAX_TEMP_C = 30.0;
    public static final double STEP_C = 0.5;
    public static final double DEFAULT_TEMP_C = 22.0;
    public static final int RUNTIME_MINUTES = 15;

    public final boolean active;
    public final double targetTemperatureCelsius;
    public final boolean hasTemperature;
    public final long timestampMillis;

    public ClimateControlStatus(boolean active, double targetTemperatureCelsius,
                                boolean hasTemperature, long timestampMillis) {
        this.active = active;
        this.hasTemperature = hasTemperature && Double.isFinite(targetTemperatureCelsius)
                && targetTemperatureCelsius >= 15.0 && targetTemperatureCelsius <= 32.0;
        this.targetTemperatureCelsius = this.hasTemperature
                ? clampTemperature(targetTemperatureCelsius) : Double.NaN;
        this.timestampMillis = timestampMillis;
    }

    public static double clampTemperature(double celsius) {
        if (!Double.isFinite(celsius)) return DEFAULT_TEMP_C;
        double clamped = Math.max(MIN_TEMP_C, Math.min(MAX_TEMP_C, celsius));
        return Math.round(clamped * 2.0) / 2.0;
    }

    public static double stepTemperature(double currentCelsius, double deltaCelsius) {
        double base = Double.isFinite(currentCelsius) ? currentCelsius : DEFAULT_TEMP_C;
        return clampTemperature(base + deltaCelsius);
    }

    public double targetOrDefault(double fallbackCelsius) {
        if (hasTemperature && Double.isFinite(targetTemperatureCelsius)) {
            return targetTemperatureCelsius;
        }
        return clampTemperature(fallbackCelsius);
    }

    public static final class CommandAck {
        public final String commandRequestId;
        public final String commandStatus;
        public final String commandResponseCode;
        public final String commandResponsePayload;

        public CommandAck(String commandRequestId, String commandStatus,
                          String commandResponseCode, String commandResponsePayload) {
            this.commandRequestId = commandRequestId != null ? commandRequestId : "";
            this.commandStatus = commandStatus != null ? commandStatus : "";
            this.commandResponseCode = commandResponseCode != null ? commandResponseCode : "";
            this.commandResponsePayload = commandResponsePayload != null ? commandResponsePayload : "";
        }

        public boolean isExplicitFailure() {
            String status = commandStatus.trim().toLowerCase(java.util.Locale.ROOT);
            if ("failed".equals(status) || "failure".equals(status) || "error".equals(status)
                    || "rejected".equals(status) || "denied".equals(status) || "cancelled".equals(status)) {
                return true;
            }
            String code = commandResponseCode.trim().toLowerCase(java.util.Locale.ROOT);
            return "error".equals(code) || "failed".equals(code) || "rejected".equals(code)
                    || "forbidden".equals(code) || "unauthorized".equals(code);
        }
    }
}
