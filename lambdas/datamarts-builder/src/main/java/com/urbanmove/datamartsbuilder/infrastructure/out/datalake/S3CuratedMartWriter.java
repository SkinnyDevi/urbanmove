package com.urbanmove.datamartsbuilder.infrastructure.out.datalake;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.CuratedMartWriter;

import software.amazon.awssdk.services.s3.S3Client;

import java.util.Objects;

/** Adaptador S3 para escritura de los 7 Data Marts en curated/domain=<domain>/. */
public final class S3CuratedMartWriter implements CuratedMartWriter {

    private final S3Client s3;
    private final String bucket;
    private final ObjectMapper json;

    public S3CuratedMartWriter(S3Client s3, String bucket, ObjectMapper json) {
        this.s3 = Objects.requireNonNull(s3, "s3");
        this.bucket = Objects.requireNonNull(bucket, "bucket");
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public void writeDemand(DemandMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void writeFleet(FleetMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void writeMaintenance(MaintenanceMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void writeOperations(OperationsMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void writeRides(RidesMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void writeReservations(ReservationsMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void writeUsers(UsersMart mart) {
        Objects.requireNonNull(mart, "mart");
    }
}
