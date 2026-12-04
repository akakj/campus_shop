package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.s3.S3Client;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;

import java.util.Optional;

/**
 * S3 implementation of {@link ManifestArchive}. The bucket is pre-created by the environment; never
 * create it here.
 *
 * <p>Student: implement the three methods with the injected {@link S3Client} — see CW2 spec §4.1.
 */
@Repository
@Profile("!inmemory")
public class S3ManifestArchive implements ManifestArchive {

    private final S3Client s3;
    private final String bucket;

    public S3ManifestArchive(S3Client s3, DispatchProperties properties) {
        this.s3 = s3;
        this.bucket = properties.archive().bucket();
    }

    /** PutObject: the exact bytes, content type application/json. */
    @Override
    public void archive(String manifestKey, byte[] manifest) {
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket).key(manifestKey)
                .contentType("application/json").build();

        s3.putObject(request, RequestBody.fromBytes(manifest));
    }

    /** GetObject: the stored bytes, or empty when the key does not exist. */
    @Override
    public Optional<byte[]> fetch(String manifestKey) {
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(bucket).key(manifestKey).build();

        try {
            byte[] manifest = s3.getObjectAsBytes(request).asByteArray();
            return Optional.of(manifest);
        } catch (NoSuchKeyException ex) {
            return Optional.empty();
        }
    }

    /** DeleteObject. */
    @Override
    public void remove(String manifestKey) {
        DeleteObjectRequest request = DeleteObjectRequest.builder()
                .bucket(bucket).key(manifestKey).build();

        s3.deleteObject(request);
    }
}
