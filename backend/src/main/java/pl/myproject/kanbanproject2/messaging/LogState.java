package pl.myproject.kanbanproject2.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "log_state")
public class LogState {

    @Id
    private Short id;

    @Column(name = "tree_size", nullable = false)
    private long treeSize;

    protected LogState() {
    }
}
