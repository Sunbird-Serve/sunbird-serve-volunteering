package org.sunbird.serve.identity.config;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Stands in for a host table in the public schema, so the tests can check Hibernate validation and isolation. */
@Entity
@Table(name = "volunteering_hours")
class LegacyHours {
    @Id
    Long id;
    String userId;
    Double hours;
}
