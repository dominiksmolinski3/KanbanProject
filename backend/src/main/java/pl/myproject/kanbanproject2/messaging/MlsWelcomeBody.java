package pl.myproject.kanbanproject2.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;

@Entity
@Table(name = "mls_welcome_bodies")
@IdClass(MlsWelcomeBody.Commit.class)
public class MlsWelcomeBody {

    public record Commit(Long conversationId, Long seq) implements Serializable {
    }

    @Id
    @Column(name = "conversation_id")
    private Long conversationId;

    @Id
    @Column(name = "seq")
    private Long seq;

    @Column(name = "body", nullable = false)
    private byte[] body;

    protected MlsWelcomeBody() {
    }
}
