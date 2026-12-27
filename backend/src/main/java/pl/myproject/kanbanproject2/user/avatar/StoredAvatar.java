package pl.myproject.kanbanproject2.user.avatar;

public record StoredAvatar(String blobName, String contentType, Long sizeBytes) {

    public String version() {
        return blobName.substring(blobName.lastIndexOf('/') + 1);
    }
}
