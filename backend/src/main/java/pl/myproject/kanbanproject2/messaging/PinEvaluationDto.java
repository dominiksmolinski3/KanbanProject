package pl.myproject.kanbanproject2.messaging;

/** Version 2 puts a nonce and the encrypted answer in {@code evaluated}, under the key inside {@code encapsulation}. */
public record PinEvaluationDto(byte[] evaluated, byte[] encapsulation) {
}
