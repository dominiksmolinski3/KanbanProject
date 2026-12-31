package pl.myproject.kanbanproject2.messaging;

/**
 * Version 2 puts a nonce and the encrypted answer in {@code evaluated}, under the key inside {@code encapsulation}.
 * {@code salt} is only there for a new PIN, and comes back when the PIN is stored.
 */
public record PinEvaluationDto(byte[] evaluated, byte[] encapsulation, byte[] salt) {
}
