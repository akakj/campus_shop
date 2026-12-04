package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link DynamoShipmentRepository} with a mocked {@link DynamoDbClient}: the requests
 * it builds are captured and inspected, and the responses are supplied by the test.
 */

@ExtendWith(MockitoExtension.class)
class DynamoShipmentRepositoryTest {

    private static final String TABLE = "test-shipments";

    private static final ShipmentItem ITEM = new ShipmentItem(
            "ship-123", "MAN-001", "CARRIER-001",
            LocalDate.of(2026, 11, 20),
            Instant.parse("2026-11-20T09:15:00Z"),
            ShipmentState.REGISTERED,
            2,
            new BigDecimal("15.68"),
            "manifests/CARRIER-001/ship-123.json");

    @Mock
    private DynamoDbClient dynamo;

    private DynamoShipmentRepository repository;

    @BeforeEach
    void setUp() {
        DispatchProperties properties = new DispatchProperties(
                new DispatchProperties.Archive("unused-bucket"),
                new DispatchProperties.Shipments(TABLE),
                new DispatchProperties.Aws("http://localhost:4566", "eu-central-1", "test", "test"));
        repository = new DynamoShipmentRepository(dynamo, properties);
    }

    @Test
    void putWritesEveryAttributeWithTheCorrectNameAndType() {
        repository.put(ITEM);

        ArgumentCaptor<PutItemRequest> request = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(dynamo).putItem(request.capture());
        verifyNoMoreInteractions(dynamo);

        assertThat(request.getValue().tableName()).isEqualTo(TABLE);
        // Strings (S): ids, ISO-8601 dates / instants, enum name. Numbers (N): counts and money.
        assertThat(request.getValue().item()).isEqualTo(Map.of(
                "shipmentRef", s("ship-123"),
                "manifestNo", s("MAN-001"),
                "carrierId", s("CARRIER-001"),
                "dispatchDate", s("2026-11-20"),
                "registeredAt", s("2026-11-20T09:15:00Z"),
                "state", s("REGISTERED"),
                "parcelCount", n("2"),
                "totalCharge", n("15.68"),
                "manifestKey", s("manifests/CARRIER-001/ship-123.json")));
    }

    @Test
    void putNeverOverwritesAnExistingShipment() {
        repository.put(ITEM);

        ArgumentCaptor<PutItemRequest> request = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(dynamo).putItem(request.capture());

        assertThat(request.getValue().conditionExpression()).isEqualTo("attribute_not_exists(shipmentRef)");
    }

    @Test
    void getMapsAStoredItemBackToAShipmentItem() {
        when(dynamo.getItem(any(GetItemRequest.class)))
                .thenReturn(GetItemResponse.builder().item(storedAttributes(ITEM)).build());

        Optional<ShipmentItem> result = repository.get("ship-123");

        assertThat(result).contains(ITEM);

        ArgumentCaptor<GetItemRequest> request = ArgumentCaptor.forClass(GetItemRequest.class);
        verify(dynamo).getItem(request.capture());
        assertThat(request.getValue().tableName()).isEqualTo(TABLE);
        assertThat(request.getValue().key()).isEqualTo(Map.of("shipmentRef", s("ship-123")));
    }

    @Test
    void getReturnsEmptyWhenThereIsNoSuchItem() {
        // DynamoDB answers a GetItem for a missing key with a response that has no "Item".
        when(dynamo.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().build());

        assertThat(repository.get("missing")).isEmpty();
    }

    @Test
    void manifestExistsQueriesTheManifestIndexAndIsTrueWhenAnItemComesBack() {
        when(dynamo.query(any(QueryRequest.class)))
                .thenReturn(QueryResponse.builder().items(List.of(storedAttributes(ITEM))).build());

        assertThat(repository.manifestExists("MAN-001")).isTrue();

        ArgumentCaptor<QueryRequest> request = ArgumentCaptor.forClass(QueryRequest.class);
        verify(dynamo).query(request.capture());
        assertThat(request.getValue().tableName()).isEqualTo(TABLE);
        assertThat(request.getValue().indexName()).isEqualTo("manifest-index");
        assertThat(request.getValue().keyConditionExpression()).isEqualTo("manifestNo = :m");
        assertThat(request.getValue().expressionAttributeValues()).isEqualTo(Map.of(":m", s("MAN-001")));
    }

    @Test
    void manifestExistsIsFalseWhenNothingComesBack() {
        when(dynamo.query(any(QueryRequest.class)))
                .thenReturn(QueryResponse.builder().items(List.of()).build());

        assertThat(repository.manifestExists("MAN-404")).isFalse();
    }

    @Test
    void listByCarrierQueriesTheCarrierIndexInAscendingOrderAndFollowsEveryPage() {
        ShipmentItem a = item("ship-a", "MAN-A", LocalDate.of(2026, 11, 1));
        ShipmentItem b = item("ship-b", "MAN-B", LocalDate.of(2026, 11, 2));
        ShipmentItem c = item("ship-c", "MAN-C", LocalDate.of(2026, 11, 3));
        ShipmentItem d = item("ship-d", "MAN-D", LocalDate.of(2026, 11, 4));

        Map<String, AttributeValue> afterB = Map.of(
                "shipmentRef", s("ship-b"), "carrierId", s("CARRIER-001"), "dispatchDate", s("2026-11-02"));
        Map<String, AttributeValue> afterC = Map.of(
                "shipmentRef", s("ship-c"), "carrierId", s("CARRIER-001"), "dispatchDate", s("2026-11-03"));

        QueryResponse page1 = QueryResponse.builder()
                .items(List.of(storedAttributes(a), storedAttributes(b))).lastEvaluatedKey(afterB).build();
        QueryResponse page2 = QueryResponse.builder()
                .items(List.of(storedAttributes(c))).lastEvaluatedKey(afterC).build();
        QueryResponse page3 = QueryResponse.builder()
                .items(List.of(storedAttributes(d))).build(); // no LastEvaluatedKey: the last page

        lenient().when(dynamo.queryPaginator(any(QueryRequest.class))).thenCallRealMethod();
        when(dynamo.query(any(QueryRequest.class))).thenReturn(page1, page2, page3);

        List<ShipmentItem> result = repository.listByCarrier("CARRIER-001");

        assertThat(result).containsExactly(a, b, c, d);

        ArgumentCaptor<QueryRequest> requests = ArgumentCaptor.forClass(QueryRequest.class);
        verify(dynamo, times(3)).query(requests.capture());
        List<QueryRequest> sent = requests.getAllValues();

        for (QueryRequest request : sent) {
            assertThat(request.tableName()).isEqualTo(TABLE);
            assertThat(request.indexName()).isEqualTo("carrier-dispatch-index");
            assertThat(request.keyConditionExpression()).isEqualTo("carrierId = :c");
            assertThat(request.expressionAttributeValues()).isEqualTo(Map.of(":c", s("CARRIER-001")));
            assertThat(request.scanIndexForward()).isTrue(); // ascending dispatchDate
        }
        // Each follow-up request resumes exactly where the previous page stopped
        assertThat(sent.get(0).hasExclusiveStartKey()).isFalse();
        assertThat(sent.get(1).exclusiveStartKey()).isEqualTo(afterB);
        assertThat(sent.get(2).exclusiveStartKey()).isEqualTo(afterC);
    }

    @Test
    void listByCarrierReturnsAnEmptyListWhenTheCarrierHasNoShipments() {
        lenient().when(dynamo.queryPaginator(any(QueryRequest.class))).thenCallRealMethod();
        when(dynamo.query(any(QueryRequest.class)))
                .thenReturn(QueryResponse.builder().items(List.of()).build());

        assertThat(repository.listByCarrier("CARRIER-NONE")).isEmpty();
    }

    @Test
    void removeDeletesTheItemWithTheGivenShipmentKey() {
        repository.remove("ship-123");

        ArgumentCaptor<DeleteItemRequest> request = ArgumentCaptor.forClass(DeleteItemRequest.class);
        verify(dynamo).deleteItem(request.capture());
        verifyNoMoreInteractions(dynamo);

        assertThat(request.getValue().tableName()).isEqualTo(TABLE);
        assertThat(request.getValue().key()).isEqualTo(Map.of("shipmentRef", s("ship-123")));
    }

    private static AttributeValue s(String value) {
        return AttributeValue.builder().s(value).build();
    }

    private static AttributeValue n(String value) {
        return AttributeValue.builder().n(value).build();
    }

    private static ShipmentItem item(String shipmentRef, String manifestNo, LocalDate dispatchDate) {
        return new ShipmentItem(shipmentRef, manifestNo, "CARRIER-001", dispatchDate,
                Instant.parse("2026-11-20T09:15:00Z"), ShipmentState.REGISTERED, 1,
                new BigDecimal("9.90"), "manifests/CARRIER-001/" + shipmentRef + ".json");
    }

    /** The attribute map DynamoDB would hold (and return) for the item. */
    private static Map<String, AttributeValue> storedAttributes(ShipmentItem item) {
        return Map.of(
                "shipmentRef", s(item.shipmentRef()),
                "manifestNo", s(item.manifestNo()),
                "carrierId", s(item.carrierId()),
                "dispatchDate", s(item.dispatchDate().toString()),
                "registeredAt", s(item.registeredAt().toString()),
                "state", s(item.state().name()),
                "parcelCount", n(Integer.toString(item.parcelCount())),
                "totalCharge", n(item.totalCharge().toPlainString()),
                "manifestKey", s(item.manifestKey()));
    }
}