package pl.myproject.kanbanproject2.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

import static org.springframework.http.HttpStatus.*;

@Getter
public enum ExceptionIdentifier {

    USER_NOT_FOUND(NOT_FOUND, "User not found"),
    NOT_ACCOUNT_OWNER(FORBIDDEN, "You can only modify your own account"),
    DEMO_ACCOUNT_LOCKED(FORBIDDEN, "This shared demo account cannot be changed or deleted"),

    AVATAR_NOT_FOUND(NOT_FOUND, "Avatar not found"),
    INVALID_AVATAR_FILE_TYPE(UNSUPPORTED_MEDIA_TYPE, "Only image files are allowed"),
    AVATAR_FILE_TOO_LARGE(PAYLOAD_TOO_LARGE, "The maximum file size is 1 MB"),
    FILE_UPLOAD_FAILED(INTERNAL_SERVER_ERROR, "A server error occurred while processing the file"),

    ATTACHMENT_NOT_FOUND(NOT_FOUND, "Attachment not found"),
    ATTACHMENT_TOO_LARGE(PAYLOAD_TOO_LARGE, "The maximum attachment size is 10 MB"),
    INVALID_ATTACHMENT(BAD_REQUEST, "The uploaded file cannot be attached"),
    ATTACHMENT_STORAGE_UNAVAILABLE(SERVICE_UNAVAILABLE,
            "File storage is not configured, so attachments cannot be stored"),
    ATTACHMENT_TRANSFER_BUSY(SERVICE_UNAVAILABLE,
            "Too many attachment transfers are in progress, please try again shortly"),
    ATTACHMENT_QUOTA_EXCEEDED(PAYLOAD_TOO_LARGE, "This board has reached its attachment quota"),
    ATTACHMENT_RANGE_NOT_SATISFIABLE(REQUESTED_RANGE_NOT_SATISFIABLE,
            "The requested byte range is outside this attachment"),

    INVALID_SEARCH(BAD_REQUEST, "The search request cannot be served as asked"),

    INVALID_ACTIVITY_REQUEST(BAD_REQUEST, "The activity feed cannot be paged as asked"),

    INVALID_COMMENT_REQUEST(BAD_REQUEST, "The comment thread cannot be paged as asked"),

    COMMENT_NOT_FOUND(NOT_FOUND, "Comment not found"),
    NOT_COMMENT_AUTHOR(FORBIDDEN, "Only the author can change this comment"),

    INVALID_FLOW_REQUEST(BAD_REQUEST, "The flow metrics cannot be computed as asked"),

    INVALID_CREDENTIALS(UNAUTHORIZED, "Invalid email or password"),
    WRONG_PASSWORD(BAD_REQUEST, "The current password is not correct"),
    EMAIL_UNCHANGED(BAD_REQUEST, "That is already the address on this account"),
    SESSION_NOT_FOUND(NOT_FOUND, "Session not found"),
    VERIFICATION_CODE_EXPIRED(BAD_REQUEST, "The verification code has expired"),
    INVALID_VERIFICATION_CODE(BAD_REQUEST, "Invalid verification code"),
    CAPTCHA_FAILED(BAD_REQUEST, "Captcha verification failed, please try again"),
    INVALID_RESET_CODE(BAD_REQUEST, "Invalid password reset code"),
    RESET_CODE_EXPIRED(BAD_REQUEST, "The password reset code has expired"),
    EMAIL_SEND_FAILED(INTERNAL_SERVER_ERROR, "Failed to send the email message"),
    TOO_MANY_REQUESTS(HttpStatus.TOO_MANY_REQUESTS, "Too many requests, please try again later"),

    TASK_NOT_FOUND(NOT_FOUND, "Task not found"),
    SUBTASK_NOT_FOUND(NOT_FOUND, "Subtask not found"),
    INVALID_SUBTASK(BAD_REQUEST, "That change to the subtask is not allowed"),
    PARENT_TASK_NOT_FOUND(NOT_FOUND, "Parent task not found"),
    PARENT_TASK_NOT_SET(NOT_FOUND, "The task does not have a parent task"),
    CYCLIC_TASK_DEPENDENCY(BAD_REQUEST, "The dependency would create a cycle, which is not allowed"),
    PARENT_TASK_NOT_COMPLETED(BAD_REQUEST, "A task cannot be completed before its parent tasks are completed"),
    USER_WIP_LIMIT_EXCEEDED(BAD_REQUEST, "The user's WIP limit has been exceeded"),

    COLUMN_NOT_FOUND(NOT_FOUND, "Column not found"),
    ROW_NOT_FOUND(NOT_FOUND, "Row not found"),

    INVALID_REORDER(BAD_REQUEST, "The requested order cannot be applied"),
    INVALID_LABELS(BAD_REQUEST, "Labels must be 1 to 255 characters, at most 20 per task"),

    BOARD_NOT_FOUND(NOT_FOUND, "Board not found"),
    NOT_BOARD_OWNER(FORBIDDEN, "Only the board owner can do that"),
    CANNOT_REMOVE_BOARD_OWNER(BAD_REQUEST, "The board owner cannot be removed from the board"),
    BOARD_MISMATCH(BAD_REQUEST, "That object belongs to a different board"),
    VIEWER_READ_ONLY(FORBIDDEN, "This board is read-only for you"),

    INVITATION_NOT_FOUND(NOT_FOUND, "Invitation not found"),
    ALREADY_BOARD_MEMBER(BAD_REQUEST, "That person is already on this board"),

    UNSUPPORTED_LOCALE(BAD_REQUEST, "That language is not one this application can write mail in"),

    MESSAGING_UNAVAILABLE(NOT_FOUND, "Encrypted messaging is not available"),
    IDENTITY_KEY_EXISTS(CONFLICT, "This account already has a messaging identity key"),
    IDENTITY_KEY_NOT_FOUND(NOT_FOUND, "This account has no messaging identity key yet"),
    INVALID_CRYPTO_KEY(BAD_REQUEST, "The key is malformed or its signature does not verify"),
    CRYPTO_DEVICE_NOT_FOUND(NOT_FOUND, "Messaging device not found"),
    INVALID_KEY_PACKAGES(BAD_REQUEST, "Those key packages cannot be stored"),
    PIN_NOT_SET(NOT_FOUND, "This account has no messaging PIN"),
    PIN_INCORRECT(BAD_REQUEST, "That PIN is not correct"),
    PIN_LOCKED(LOCKED, "The PIN is locked after too many wrong attempts"),
    PIN_VERSION_MISMATCH(CONFLICT, "This page checks PINs differently from the server - reload it"),
    CONVERSATION_NOT_FOUND(NOT_FOUND, "Conversation not found"),
    NOT_CONVERSATION_ADMIN(FORBIDDEN, "Only an admin of this conversation can do that"),
    INVALID_CONVERSATION_REQUEST(BAD_REQUEST, "That change to the conversation is not allowed"),
    RECIPIENT_NOT_SET_UP(CONFLICT, "That person has not set up encrypted messages yet"),
    STALE_EPOCH(CONFLICT, "The conversation has moved on - fetch what is new and try again"),
    MESSAGE_TOO_LARGE(PAYLOAD_TOO_LARGE, "The message is too large"),
    DEVICE_LINK_NOT_FOUND(NOT_FOUND, "That device link does not exist or has expired"),
    DEVICE_LINK_ANSWERED(CONFLICT, "That device link has already been approved"),
    HISTORY_BACKUP_NOT_FOUND(NOT_FOUND, "This account has no message history backup"),
    HISTORY_BACKUP_CONFLICT(CONFLICT, "Another device saved the history backup first - merge it and try again"),
    HISTORY_BACKUP_TOO_LARGE(PAYLOAD_TOO_LARGE, "The message history backup is larger than 10 MB"),
    LOG_HEAD_NOT_FOUND(NOT_FOUND, "The key log has not signed a head yet"),
    INVALID_LOG_RANGE(BAD_REQUEST, "The key log cannot prove that range"),
    PUSH_NOT_CONFIGURED(SERVICE_UNAVAILABLE, "Push notifications are not configured on this server"),
    INVALID_PUSH_ENDPOINT(BAD_REQUEST, "That push address is not accepted"),

    CONCURRENT_MODIFICATION(CONFLICT, "This item was changed by someone else - reload and try again"),
    DATA_CONFLICT(CONFLICT, "That value conflicts with data that is already stored"),

    MAIL_DELIVERY_REPORT_NOT_FOUND(NOT_FOUND, "Not found");

    private final HttpStatus status;
    private final String defaultMessage;

    ExceptionIdentifier(HttpStatus status, String defaultMessage) {
        this.status = status;
        this.defaultMessage = defaultMessage;
    }
}
