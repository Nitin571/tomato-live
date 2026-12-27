package com.tomato.live.order;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.common.Geo;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** The aliases accept common spellings of the same field, because the brief does not fix this body. */
public record CreateOrderRequest(
        @NotNull @JsonAlias("restaurantId") UUID restaurantId,
        @NotEmpty @Size(max = 50) List<@NotNull @Valid Item> items,
        @Valid @JsonAlias({"dropoff", "drop_location", "delivery", "delivery_location", "deliveryLocation", "location"}) Geo.Point drop) {

    public record Item(
            @NotBlank @Size(max = 200) String name,
            @NotNull @Min(1) @Max(100) Integer qty,
            @DecimalMin("0.01") @DecimalMax("100000") @Digits(integer = 6, fraction = 2) BigDecimal price) {

        /** An item may be sent with only an id. Then the id is used as its name; a real name always wins. */
        @JsonCreator
        static Item read(@JsonProperty("name") @JsonAlias("title") String name,
                         @JsonProperty("id") @JsonAlias({"item_id", "itemId", "menu_item_id", "menuItemId", "product_id", "productId", "sku"}) String id,
                         @JsonProperty("qty") @JsonAlias({"quantity", "count"}) Integer qty,
                         @JsonProperty("price") @JsonAlias({"unit_price", "unitPrice"}) BigDecimal price) {
            return new Item(name != null ? name : id, qty, price);
        }
    }
}
