package com.tomato.live.common;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

public final class Geo {
    private Geo() {}

    /** Redis GEO cannot store latitudes beyond about 85 degrees, hence the limit. */
    public record Point(
            @NotNull @DecimalMin("-85") @DecimalMax("85") @JsonAlias("latitude") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") @JsonAlias({"longitude", "lon"}) Double lng) {}

    /** Straight-line distance over the earth's surface (haversine formula). */
    public static double metres(Point a, Point b) {
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLng = Math.toRadians(b.lng() - a.lng());
        double h = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat())) * Math.pow(Math.sin(dLng / 2), 2);
        return 2 * 6_371_000 * Math.asin(Math.sqrt(h));
    }
}
