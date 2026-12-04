package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link S3ManifestArchive} with a mocked {@link S3Client}: the requests it builds are
 * captured and inspected, and the responses are supplied by the test.
 */
@ExtendWith(MockitoExtension.class)
class S3ManifestArchiveTest {

    private static final String BUCKET = "test-manifest-bucket";
    private static final String KEY = "manifests/CARRIER-001/ship-123.json";

    @Mock
    private S3Client s3;

    private S3ManifestArchive archive;

    @BeforeEach
    void setUp() {
        DispatchProperties properties = new DispatchProperties(
                new DispatchProperties.Archive(BUCKET),
                new DispatchProperties.Shipments("unused-table"),
                new DispatchProperties.Aws("http://localhost:4566", "eu-central-1", "test", "test"));
        archive = new S3ManifestArchive(s3, properties);
    }

    @Test
    void archiveSendsTheExactBytesToTheConfiguredBucketAndKeyAsJson() throws IOException {
        // Deliberately "ugly" JSON
        byte[] manifest = "{\r\n  \"manifestNo\" :  \"MAN-001\",\r\n  \"carrierInternalNotes\": \"caf\u00e9 \u2713\"  }\r\n"
                .getBytes(StandardCharsets.UTF_8);

        archive.archive(KEY, manifest);

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        ArgumentCaptor<RequestBody> body = ArgumentCaptor.forClass(RequestBody.class);
        verify(s3).putObject(request.capture(), body.capture());
        verifyNoMoreInteractions(s3);

        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo(KEY);
        assertThat(request.getValue().contentType()).isEqualTo("application/json");
        try (InputStream sent = body.getValue().contentStreamProvider().newStream()) {
            assertThat(sent.readAllBytes()).isEqualTo(manifest);
        }
    }

    @Test
    void fetchReturnsTheStoredBytesFromTheConfiguredBucketAndKey() {
        byte[] stored = "{\"manifestNo\":\"MAN-001\"}".getBytes(StandardCharsets.UTF_8);
        when(s3.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), stored));

        Optional<byte[]> result = archive.fetch(KEY);

        assertThat(result).isPresent();
        assertThat(result.get()).isEqualTo(stored);

        ArgumentCaptor<GetObjectRequest> request = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(s3).getObjectAsBytes(request.capture());
        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo(KEY);
    }

    @Test
    void fetchOfAMissingKeyReturnsEmpty() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("The specified key does not exist.").build());

        assertThat(archive.fetch(KEY)).isEmpty();
    }

    @Test
    void fetchDoesNotSwallowOtherS3Failures() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(500).message("Internal error").build());

        assertThatThrownBy(() -> archive.fetch(KEY)).isInstanceOf(S3Exception.class);
    }

    @Test
    void removeDeletesTheObjectWithTheGivenKeyFromTheConfiguredBucket() {
        archive.remove(KEY);

        ArgumentCaptor<DeleteObjectRequest> request = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3).deleteObject(request.capture());
        verifyNoMoreInteractions(s3);

        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo(KEY);
    }
}