package pl.myproject.kanbanproject2.messaging;

/** Version 2 encrypts {@code evaluated} to the key inside {@code encapsulation}; version 1 has no encapsulation. */
public record PinEvaluationDto(byte[] evaluated, byte[] encapsulation) {
}
