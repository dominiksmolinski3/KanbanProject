package pl.myproject.kanbanproject2.messaging;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** The epoch of the group a founding commit takes the place of, and the id of the group it founds. */
public record ReplacedGroup(
        @NotNull @Positive Long epoch,
        @NotNull @Size(min = ConversationService.GROUP_ID_BYTES, max = ConversationService.GROUP_ID_BYTES)
        byte[] groupId) {
}
