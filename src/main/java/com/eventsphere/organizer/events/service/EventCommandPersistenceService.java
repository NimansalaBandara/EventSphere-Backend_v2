package com.eventsphere.organizer.events.service;

import com.eventsphere.identity.entity.Role;
import com.eventsphere.identity.entity.User;
import com.eventsphere.identity.repository.UserRepository;
import com.eventsphere.organizer.events.dto.EventResponse;
import com.eventsphere.organizer.events.entity.Event;
import com.eventsphere.organizer.events.entity.EventStatus;
import com.eventsphere.organizer.events.repository.EventRepository;
import com.eventsphere.organizer.team.entity.Organizer;
import com.eventsphere.organizer.team.repository.OrganizerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

@Service
public class EventCommandPersistenceService {

    private final EventRepository eventRepository;
    private final OrganizerRepository organizerRepository;
    private final UserRepository userRepository;

    public EventCommandPersistenceService(EventRepository eventRepository,
                                          OrganizerRepository organizerRepository,
                                          UserRepository userRepository) {
        this.eventRepository = eventRepository;
        this.organizerRepository = organizerRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public EventResponse createEvent(UUID organizerId, String title, String description, String category,
                                     LocalDateTime eventDate, String location, Integer totalCapacity,
                                     String coverImageUrl, String approvalDocumentUrl) {
        Organizer organizer = organizerRepository.findByUserId(organizerId)
                .orElseGet(() -> {
                    User user = userRepository.findById(organizerId)
                            .orElseThrow(() -> new IllegalArgumentException("User not found: " + organizerId));

                    if (user.getRole() != Role.ORGANIZER && user.getRole() != Role.CO_ORGANIZER) {
                        throw new IllegalArgumentException("Organizer not found for user: " + organizerId);
                    }

                    Organizer newOrganizer = new Organizer();
                    newOrganizer.setId(organizerId);
                    newOrganizer.setUserId(organizerId);
                    newOrganizer.setTenantId(user.getTenant().getId());
                    newOrganizer.setOrganizationName(user.getFullName() + " Organization");
                    newOrganizer.setContactEmail(user.getEmail());
                    return organizerRepository.save(newOrganizer);
                });

        Event event = new Event();
        event.setOrganizer(organizer);
        event.setTitle(title);
        event.setDescription(description);
        event.setCategory(category);
        event.setEventDate(eventDate);
        event.setLocation(location);
        event.setTotalCapacity(totalCapacity);
        event.setCoverImageUrl(coverImageUrl);
        event.setApprovalDocumentUrl(approvalDocumentUrl);
        event.setTenantId(organizer.getTenantId());
        event.setStatus(EventStatus.PENDING_APPROVAL);
        return EventResponse.from(eventRepository.save(event));
    }

    @Transactional
    public EventResponse updateEvent(UUID eventId, UUID organizerId, String title, String description,
                                     String category, LocalDateTime eventDate, String location,
                                     Integer totalCapacity, String coverImageUrl, String approvalDocumentUrl) {
        Event event = eventRepository.findByIdAndOrganizerUserId(eventId, organizerId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Event not found or does not belong to this organizer: " + eventId));

        if (title != null && !title.isBlank()) event.setTitle(title);
        if (description != null) event.setDescription(description);
        if (category != null) event.setCategory(category);
        if (eventDate != null) event.setEventDate(eventDate);
        if (location != null) event.setLocation(location);
        if (totalCapacity != null) event.setTotalCapacity(totalCapacity);
        if (coverImageUrl != null) event.setCoverImageUrl(coverImageUrl);
        if (approvalDocumentUrl != null) event.setApprovalDocumentUrl(approvalDocumentUrl);

        return EventResponse.from(eventRepository.save(event));
    }
}
