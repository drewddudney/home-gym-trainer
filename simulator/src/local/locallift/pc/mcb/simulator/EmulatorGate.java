package local.locallift.pc.mcb.simulator;

/** Where the simulator may run: an emulator (Intel or ARM), never the trainer's own board. Pure function. */
public final class EmulatorGate {
    public static final String PACKAGE = "local.locallift.pc.mcb.simulator";
    private EmulatorGate() {}

    public static boolean allow(String packageName, String serial, String hardware, String[] supportedAbis) {
        if (!PACKAGE.equals(packageName)) return false;
        if (serial==null || serial.matches("[0-9]+") || "mt8163".equals(hardware)) return false;
        if (!("ranchu".equals(hardware) || "goldfish".equals(hardware))) return false;
        return contains(supportedAbis, "x86_64") || contains(supportedAbis, "arm64-v8a");
    }

    private static boolean contains(String[] values, String target) {
        if (values == null) return false;
        for (String value : values) if (target.equals(value)) return true;
        return false;
    }
}
