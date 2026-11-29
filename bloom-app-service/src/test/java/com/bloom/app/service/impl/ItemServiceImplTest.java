package com.bloom.app.service.impl;

import com.bloom.app.api.dto.request.item.CreateItemRequest;
import com.bloom.app.api.dto.request.item.FilterItemRequest;
import com.bloom.app.api.dto.request.item.UpdateItemRequest;
import com.bloom.app.api.dto.response.item.ItemResponse;
import com.bloom.app.domain.enums.MovementSourceType;
import com.bloom.app.domain.enums.MovementType;
import com.bloom.app.domain.enums.StockLocation;
import com.bloom.app.domain.exception.BaseUnitOfMeasureImmutableException;
import com.bloom.app.domain.exception.FractionalQuantityPolicyImmutableException;
import com.bloom.app.domain.exception.ItemSkuAlreadyExistsException;
import com.bloom.app.domain.exception.ResourceNotFoundException;
import com.bloom.app.domain.model.Item;
import com.bloom.app.domain.model.ItemCategory;
import com.bloom.app.domain.model.UnitOfMeasure;
import com.bloom.app.persistence.repository.ItemCategoryCounterRepository;
import com.bloom.app.persistence.repository.ItemCategoryRepository;
import com.bloom.app.persistence.repository.ItemRepository;
import com.bloom.app.service.StockMovementService;
import com.bloom.app.service.mapper.ItemMapper;
import com.bloom.app.service.util.PdfGeneratorUtil;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.hibernate.exception.ConstraintViolationException;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ItemServiceImplTest {
    private final ItemRepository itemRepository = mock(ItemRepository.class);
    private final ItemCategoryRepository itemCategoryRepository = mock(ItemCategoryRepository.class);
    private final ItemCategoryCounterRepository itemCategoryCounterRepository =
        mock(ItemCategoryCounterRepository.class);
    private final ItemMapper itemMapper = mock(ItemMapper.class);
    private final PdfGeneratorUtil pdfGeneratorUtil = mock(PdfGeneratorUtil.class);
    private final StockMovementService stockMovementService = mock(StockMovementService.class);
    private final ItemServiceImpl service = new ItemServiceImpl(
        itemRepository,
        itemCategoryRepository,
        itemCategoryCounterRepository,
        itemMapper,
        pdfGeneratorUtil,
        stockMovementService
    );

    @Test
    void duplicateCreationIsRejectedBeforeMappingSavingOrOpeningStock() {
        CreateItemRequest request = CreateItemRequest.builder()
            .categoryCode("KAIN").sku("TAKEN").price(BigDecimal.TEN)
            .stockStore(BigDecimal.TEN).stockWarehouse(BigDecimal.TEN).build();
        when(itemCategoryRepository.findByCode("KAIN")).thenReturn(Optional.of(category(true)));
        when(itemRepository.existsBySku("TAKEN")).thenReturn(true);

        assertThatThrownBy(() -> service.createItem(request))
            .isInstanceOf(ItemSkuAlreadyExistsException.class)
            .hasMessage("Item SKU already exists: TAKEN");

        verify(itemRepository, never()).saveAndFlush(any());
        verifyNoInteractions(itemMapper, stockMovementService, itemCategoryCounterRepository);
    }

    @Test
    void generatedSkuCollisionUsesTheSameConflictBeforeOpeningStock() {
        ItemCategory category = category(true);
        category.setId(7L);
        when(itemCategoryRepository.findByCode("KAIN")).thenReturn(Optional.of(category));
        when(itemCategoryCounterRepository.incrementAndGetSequence(7L)).thenReturn(1L);
        when(itemRepository.existsBySku("KAIN-00001")).thenReturn(true);

        assertThatThrownBy(() -> service.createItem(CreateItemRequest.builder()
                .categoryCode("KAIN").price(BigDecimal.TEN).build()))
            .isInstanceOf(ItemSkuAlreadyExistsException.class)
            .hasMessage("Item SKU already exists: KAIN-00001");

        verify(itemRepository, never()).saveAndFlush(any());
        verifyNoInteractions(itemMapper, stockMovementService);
    }

    @Test
    void conflictingUpdateIsRejectedBeforeMutatingTheManagedItem() {
        Item item = item(42L, true, true);
        item.setName("Original");
        UpdateItemRequest request = UpdateItemRequest.builder()
            .sku("TAKEN").name("Rejected rename").price(BigDecimal.TEN).build();
        when(itemRepository.findItemBySku("ITEM-1")).thenReturn(Optional.of(item));
        when(itemRepository.existsBySku("TAKEN")).thenReturn(true);

        assertThatThrownBy(() -> service.updateItem("ITEM-1", request))
            .isInstanceOf(ItemSkuAlreadyExistsException.class)
            .hasMessage("Item SKU already exists: TAKEN");

        assertThat(item.getSku()).isEqualTo("ITEM-1");
        assertThat(item.getName()).isEqualTo("Original");
        verify(itemRepository, never()).saveAndFlush(any());
        verifyNoInteractions(itemMapper, stockMovementService);
    }

    @Test
    void keepingOwnSkuDoesNotCheckItAgainstItself() {
        Item item = item(42L, true, true);
        UpdateItemRequest request = UpdateItemRequest.builder().sku("ITEM-1").name("Renamed").build();
        ItemResponse expected = stubSuccessfulUpdate(item, request, true);

        assertThat(service.updateItem("ITEM-1", request)).isSameAs(expected);

        verify(itemRepository, never()).existsBySku(any());
        verify(itemMapper).updateRequestToEntity(request, item);
        verify(itemRepository).saveAndFlush(item);
    }

    @Test
    void omittedSkuRemainsAPartialUpdate() {
        Item item = item(42L, true, true);
        UpdateItemRequest request = UpdateItemRequest.builder().name("Renamed").build();
        ItemResponse expected = stubSuccessfulUpdate(item, request, false);

        assertThat(service.updateItem("ITEM-1", request)).isSameAs(expected);

        verify(itemRepository, never()).existsBySku(any());
        assertThat(item.getSku()).isEqualTo("ITEM-1");
    }

    @Test
    void unrelatedCreateIntegrityFailureIsNotReportedAsDuplicateSkuOrGivenOpeningStock() {
        Item item = item(null, true, true);
        CreateItemRequest request = CreateItemRequest.builder()
            .categoryCode("KAIN").sku("ITEM-1").price(BigDecimal.TEN).stockStore(BigDecimal.TEN).build();
        when(itemCategoryRepository.findByCode("KAIN")).thenReturn(Optional.of(category(true)));
        when(itemMapper.createRequestToEntity(request)).thenReturn(item);
        DataIntegrityViolationException failure = new DataIntegrityViolationException("not-null failure");
        when(itemRepository.saveAndFlush(item)).thenThrow(failure);

        assertThatThrownBy(() -> service.createItem(request)).isSameAs(failure);

        verifyNoInteractions(stockMovementService);
    }

    @Test
    void unrelatedUniqueConstraintOnUpdateIsNotReportedAsDuplicateSku() {
        Item item = item(42L, true, true);
        UpdateItemRequest request = UpdateItemRequest.builder().sku("ITEM-1").build();
        when(itemRepository.findItemBySku("ITEM-1")).thenReturn(Optional.of(item));
        DataIntegrityViolationException failure = new DataIntegrityViolationException("other unique key",
            new ConstraintViolationException("duplicate", new SQLException("duplicate", "23505"),
                "some_other_unique_key"));
        when(itemRepository.saveAndFlush(item)).thenThrow(failure);

        assertThatThrownBy(() -> service.updateItem("ITEM-1", request)).isSameAs(failure);
    }

    @Test
    void recordsNonzeroOpeningBalancesAsLedgerMovements() {
        CreateItemRequest request = CreateItemRequest.builder()
            .name("Fabric")
            .categoryCode("FAB")
            .sku("FAB-00001")
            .price(BigDecimal.TEN)
            .baseUnitOfMeasure(UnitOfMeasure.METER)
            .fractionalQuantityAllowed(true)
            .stockStore(new BigDecimal("1.2500"))
            .stockWarehouse(new BigDecimal("2.0000"))
            .build();
        ItemCategory category = ItemCategory.builder().code("FAB").build();
        Item item = item(42L, true, true);
        item.setId(null);
        ItemResponse expectedResponse = ItemResponse.builder()
            .sku("FAB-00001")
            .hasStockMovements(true)
            .build();

        when(itemCategoryRepository.findByCode("FAB")).thenReturn(Optional.of(category));
        when(itemMapper.createRequestToEntity(request)).thenReturn(item);
        when(itemRepository.saveAndFlush(item)).thenAnswer(invocation -> {
            Item savedItem = invocation.getArgument(0);
            assertThat(savedItem.getStockStore()).isEqualByComparingTo(BigDecimal.ZERO);
            assertThat(savedItem.getStockWarehouse()).isEqualByComparingTo(BigDecimal.ZERO);
            savedItem.setId(42L);
            return savedItem;
        });
        when(itemMapper.itemToItemResponse(item, true)).thenReturn(expectedResponse);

        ItemResponse response = service.createItem(request);

        assertThat(response).isSameAs(expectedResponse);
        verify(stockMovementService).recordMovement(
            eq(MovementSourceType.OPENING_BALANCE),
            eq(42L),
            same(item),
            argThat(quantity -> quantity.compareTo(new BigDecimal("1.2500")) == 0),
            eq(MovementType.IN),
            eq("FAB-00001"),
            eq(StockLocation.STORE)
        );
        verify(stockMovementService).recordMovement(
            eq(MovementSourceType.OPENING_BALANCE),
            eq(42L),
            same(item),
            argThat(quantity -> quantity.compareTo(new BigDecimal("2.0000")) == 0),
            eq(MovementType.IN),
            eq("FAB-00001"),
            eq(StockLocation.WAREHOUSE)
        );
        InOrder persistenceThenMovements = inOrder(itemRepository, stockMovementService);
        persistenceThenMovements.verify(itemRepository).saveAndFlush(item);
        persistenceThenMovements.verify(stockMovementService).recordMovement(
            eq(MovementSourceType.OPENING_BALANCE), eq(42L), same(item),
            argThat(quantity -> quantity.compareTo(new BigDecimal("1.2500")) == 0),
            eq(MovementType.IN), eq("FAB-00001"), eq(StockLocation.STORE));
    }

    @Test
    void acceptsOmittedOpeningBalancesWithoutMovements() {
        CreateItemRequest request = CreateItemRequest.builder()
            .name("Fabric")
            .categoryCode("FAB")
            .sku("FAB-00002")
            .price(BigDecimal.TEN)
            .baseUnitOfMeasure(UnitOfMeasure.METER)
            .fractionalQuantityAllowed(true)
            .stockStore(null)
            .stockWarehouse(null)
            .build();
        ItemCategory category = ItemCategory.builder().code("FAB").build();
        Item item = item(null, true, true);

        when(itemCategoryRepository.findByCode("FAB")).thenReturn(Optional.of(category));
        when(itemMapper.createRequestToEntity(request)).thenReturn(item);
        when(itemRepository.saveAndFlush(item)).thenReturn(item);
        when(itemMapper.itemToItemResponse(item, false)).thenReturn(ItemResponse.builder().build());

        service.createItem(request);

        verify(itemRepository).saveAndFlush(item);
        verify(stockMovementService, never()).recordMovement(
            any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void listUsesOneBatchMovementLookupAndMapsBothLockStates() {
        FilterItemRequest filter = FilterItemRequest.builder().build();
        PageRequest pageable = PageRequest.of(0, 20);
        Item withoutMovements = item(1L, true, true);
        Item withMovements = item(2L, true, true);
        ItemResponse unlocked = ItemResponse.builder().sku("ITEM-1").hasStockMovements(false).build();
        ItemResponse locked = ItemResponse.builder().sku("ITEM-2").hasStockMovements(true).build();

        when(itemRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class), eq(pageable)))
            .thenReturn(new PageImpl<>(List.of(withoutMovements, withMovements), pageable, 2));
        when(stockMovementService.findItemIdsWithStockMovements(List.of(1L, 2L)))
            .thenReturn(Set.of(2L));
        when(itemMapper.itemToItemResponse(withoutMovements, false)).thenReturn(unlocked);
        when(itemMapper.itemToItemResponse(withMovements, true)).thenReturn(locked);

        var result = service.filterItems(filter, pageable);

        assertThat(result.getContent()).containsExactly(unlocked, locked);
        verify(stockMovementService).findItemIdsWithStockMovements(List.of(1L, 2L));
        verify(stockMovementService, never()).hasStockMovements(any());
        verify(itemMapper).itemToItemResponse(withoutMovements, false);
        verify(itemMapper).itemToItemResponse(withMovements, true);
    }

    @Test
    void detailWithoutMovementsExposesActiveAndUnlockedState() {
        Item item = item(1L, true, true);
        ItemResponse expected = ItemResponse.builder()
            .active(true)
            .hasStockMovements(false)
            .baseUnitOfMeasureLocked(false)
            .fractionalQuantityAllowedLocked(false)
            .build();
        when(itemRepository.findItemBySku("ITEM-1")).thenReturn(Optional.of(item));
        when(stockMovementService.hasStockMovements(1L)).thenReturn(false);
        when(itemMapper.itemToItemResponse(item, false)).thenReturn(expected);

        ItemResponse response = service.getItemDetails("ITEM-1");

        assertThat(response).isSameAs(expected);
        assertThat(response.isActive()).isTrue();
        assertThat(response.isBaseUnitOfMeasureLocked()).isFalse();
    }

    @Test
    void detailWithMovementsExposesInactiveAndLockedState() {
        Item item = item(2L, false, true);
        item.setSku("ITEM-2");
        ItemResponse expected = ItemResponse.builder()
            .active(false)
            .hasStockMovements(true)
            .baseUnitOfMeasureLocked(true)
            .fractionalQuantityAllowedLocked(true)
            .build();
        when(itemRepository.findItemBySku("ITEM-2")).thenReturn(Optional.of(item));
        when(stockMovementService.hasStockMovements(2L)).thenReturn(true);
        when(itemMapper.itemToItemResponse(item, true)).thenReturn(expected);

        ItemResponse response = service.getItemDetails("ITEM-2");

        assertThat(response).isSameAs(expected);
        assertThat(response.isActive()).isFalse();
        assertThat(response.isFractionalQuantityAllowedLocked()).isTrue();
    }

    @Test
    void baseUomChangeBeforeFirstMovementSucceeds() {
        Item item = item(42L, true, false);
        UpdateItemRequest request = UpdateItemRequest.builder()
            .baseUnitOfMeasure(UnitOfMeasure.LITER)
            .build();
        stubSuccessfulUpdate(item, request, false);

        service.updateItem("ITEM-1", request);

        verify(stockMovementService).validateMeasurementRuleChanges(item, UnitOfMeasure.LITER, null);
        verify(itemMapper).updateRequestToEntity(request, item);
    }

    @Test
    void baseUomChangeAfterFirstMovementIsRejected() {
        Item item = item(42L, true, false);
        UpdateItemRequest request = UpdateItemRequest.builder()
            .baseUnitOfMeasure(UnitOfMeasure.LITER)
            .build();
        when(itemRepository.findItemBySku("ITEM-1")).thenReturn(Optional.of(item));
        doThrow(new BaseUnitOfMeasureImmutableException("ITEM-1"))
            .when(stockMovementService)
            .validateMeasurementRuleChanges(item, UnitOfMeasure.LITER, null);

        assertThatThrownBy(() -> service.updateItem("ITEM-1", request))
            .isInstanceOf(BaseUnitOfMeasureImmutableException.class);

        verify(itemMapper, never()).updateRequestToEntity(request, item);
        verify(itemRepository, never()).saveAndFlush(item);
    }

    @Test
    void fractionalPolicyChangeBeforeFirstMovementSucceeds() {
        Item item = item(42L, true, false);
        UpdateItemRequest request = UpdateItemRequest.builder()
            .fractionalQuantityAllowed(true)
            .build();
        stubSuccessfulUpdate(item, request, false);

        service.updateItem("ITEM-1", request);

        verify(stockMovementService).validateMeasurementRuleChanges(item, null, true);
        verify(itemMapper).updateRequestToEntity(request, item);
    }

    @Test
    void fractionalPolicyChangeAfterFirstMovementIsRejected() {
        Item item = item(42L, true, false);
        UpdateItemRequest request = UpdateItemRequest.builder()
            .fractionalQuantityAllowed(true)
            .build();
        when(itemRepository.findItemBySku("ITEM-1")).thenReturn(Optional.of(item));
        doThrow(new FractionalQuantityPolicyImmutableException("ITEM-1"))
            .when(stockMovementService)
            .validateMeasurementRuleChanges(item, null, true);

        assertThatThrownBy(() -> service.updateItem("ITEM-1", request))
            .isInstanceOf(FractionalQuantityPolicyImmutableException.class);

        verify(itemMapper, never()).updateRequestToEntity(request, item);
        verify(itemRepository, never()).saveAndFlush(item);
    }

    @Test
    void unchangedMeasurementRulesAfterMovementAreAccepted() {
        Item item = item(42L, true, false);
        UpdateItemRequest request = UpdateItemRequest.builder()
            .baseUnitOfMeasure(UnitOfMeasure.METER)
            .fractionalQuantityAllowed(false)
            .build();
        ItemResponse expected = stubSuccessfulUpdate(item, request, true);

        ItemResponse response = service.updateItem("ITEM-1", request);

        assertThat(response).isSameAs(expected);
        verify(itemMapper).itemToItemResponse(item, true);
    }

    @Test
    void categoryBarcodeGeneratesFromActiveItemsInRepositorySkuOrder() {
        ItemCategory category = category(true);
        Item first = item(1L, true, true);
        first.setSku("KAIN-00001");
        Item second = item(2L, true, true);
        second.setSku("KAIN-00002");
        List<Item> orderedItems = List.of(first, second);
        byte[] expectedPdf = new byte[] {4, 5, 6};
        when(itemCategoryRepository.findByCode("KAIN")).thenReturn(Optional.of(category));
        when(itemRepository.findAllByCategoryAndActiveTrueOrderBySkuAsc(category))
            .thenReturn(orderedItems);
        when(pdfGeneratorUtil.generateBarcodeLayoutPdf(orderedItems)).thenReturn(expectedPdf);

        byte[] result = service.generateCategoryBarcodePdf("KAIN");

        assertThat(result).isSameAs(expectedPdf);
        verify(itemRepository).findAllByCategoryAndActiveTrueOrderBySkuAsc(category);
        verify(pdfGeneratorUtil).generateBarcodeLayoutPdf(same(orderedItems));
    }

    @Test
    void categoryBarcodeRejectsMissingCategoryBeforeItemQuery() {
        when(itemCategoryRepository.findByCode("MISSING")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.generateCategoryBarcodePdf("MISSING"))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasMessage("Item category not found");

        verifyNoInteractions(itemRepository, pdfGeneratorUtil);
    }

    @Test
    void categoryBarcodeRejectsInactiveCategoryBeforeItemQuery() {
        ItemCategory category = category(false);
        when(itemCategoryRepository.findByCode("KAIN")).thenReturn(Optional.of(category));

        assertThatThrownBy(() -> service.generateCategoryBarcodePdf("KAIN"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Category KAIN is inactive and cannot generate barcodes");

        verifyNoInteractions(itemRepository, pdfGeneratorUtil);
    }

    @Test
    void categoryBarcodeRejectsCategoryWithoutActiveItems() {
        ItemCategory category = category(true);
        when(itemCategoryRepository.findByCode("KAIN")).thenReturn(Optional.of(category));
        when(itemRepository.findAllByCategoryAndActiveTrueOrderBySkuAsc(category))
            .thenReturn(List.of());

        assertThatThrownBy(() -> service.generateCategoryBarcodePdf("KAIN"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Category KAIN has no active items to generate barcodes");

        verifyNoInteractions(pdfGeneratorUtil);
    }

    @Test
    void categoryBarcodeRejectsMoreThanMaximumLabels() {
        ItemCategory category = category(true);
        List<Item> items = categoryItems(101);
        when(itemCategoryRepository.findByCode("KAIN")).thenReturn(Optional.of(category));
        when(itemRepository.findAllByCategoryAndActiveTrueOrderBySkuAsc(category))
            .thenReturn(items);

        assertThatThrownBy(() -> service.generateCategoryBarcodePdf("KAIN"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Cannot request more than 100 barcodes at a time");

        verifyNoInteractions(pdfGeneratorUtil);
    }

    @Test
    void categoryBarcodeAcceptsExactlyMaximumLabels() {
        ItemCategory category = category(true);
        List<Item> items = categoryItems(100);
        byte[] expectedPdf = new byte[] {7, 8, 9};
        when(itemCategoryRepository.findByCode("KAIN")).thenReturn(Optional.of(category));
        when(itemRepository.findAllByCategoryAndActiveTrueOrderBySkuAsc(category))
            .thenReturn(items);
        when(pdfGeneratorUtil.generateBarcodeLayoutPdf(items)).thenReturn(expectedPdf);

        byte[] result = service.generateCategoryBarcodePdf("KAIN");

        assertThat(result).isSameAs(expectedPdf);
        verify(pdfGeneratorUtil).generateBarcodeLayoutPdf(same(items));
    }

    @Test
    void categoryBarcodeUsesRepositoryContractThatExcludesInactiveItems() {
        ItemCategory category = category(true);
        Item activeItem = item(1L, true, true);
        activeItem.setSku("KAIN-00001");
        List<Item> activeItems = List.of(activeItem);
        when(itemCategoryRepository.findByCode("KAIN")).thenReturn(Optional.of(category));
        when(itemRepository.findAllByCategoryAndActiveTrueOrderBySkuAsc(category))
            .thenReturn(activeItems);

        service.generateCategoryBarcodePdf("KAIN");

        verify(itemRepository).findAllByCategoryAndActiveTrueOrderBySkuAsc(category);
        verify(pdfGeneratorUtil).generateBarcodeLayoutPdf(same(activeItems));
    }

    private ItemResponse stubSuccessfulUpdate(
        Item item,
        UpdateItemRequest request,
        boolean hasStockMovements
    ) {
        ItemResponse response = ItemResponse.builder()
            .sku(item.getSku())
            .hasStockMovements(hasStockMovements)
            .build();
        when(itemRepository.findItemBySku(item.getSku())).thenReturn(Optional.of(item));
        when(stockMovementService.validateMeasurementRuleChanges(
            item,
            request.getBaseUnitOfMeasure(),
            request.getFractionalQuantityAllowed()
        )).thenReturn(hasStockMovements);
        when(itemRepository.saveAndFlush(item)).thenReturn(item);
        when(itemMapper.itemToItemResponse(item, hasStockMovements)).thenReturn(response);
        return response;
    }

    private Item item(Long id, boolean active, boolean fractionalQuantityAllowed) {
        return Item.builder()
            .id(id)
            .sku("ITEM-1")
            .baseUnitOfMeasure(UnitOfMeasure.METER)
            .fractionalQuantityAllowed(fractionalQuantityAllowed)
            .stockStore(BigDecimal.ZERO)
            .stockWarehouse(BigDecimal.ZERO)
            .active(active)
            .build();
    }

    private ItemCategory category(boolean active) {
        return ItemCategory.builder()
            .code("KAIN")
            .active(active)
            .build();
    }

    private List<Item> categoryItems(int count) {
        return IntStream.rangeClosed(1, count)
            .mapToObj(index -> {
                Item item = item((long) index, true, true);
                item.setSku(String.format("KAIN-%05d", index));
                return item;
            })
            .toList();
    }
}
