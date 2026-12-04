package pl.myproject.kanbanproject2.messaging;

public record PinStatusDto(boolean available, boolean set, int attemptsLeft, String version, boolean resetRequired) {

    public PinStatusDto(boolean available, boolean set, int attemptsLeft) {
        this(available, set, attemptsLeft, PinEvaluator.VERSION, false);
    }
}
