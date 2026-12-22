package com.eventsphere.organizer.events.service;

import com.eventsphere.identity.entity.User;
import com.eventsphere.identity.repository.UserRepository;
import com.eventsphere.integration.cloudinary.CloudinaryService;
import com.eventsphere.notifications.event.AttendeeEmailEvent;
import com.eventsphere.organizer.events.dto.EventResponse;
import com.eventsphere.organizer.events.entity.Event;
import com.eventsphere.organizer.events.repository.EventRepository;
import com.eventsphere.organizer.ticketing.entity.Attendee;
import com.eventsphere.organizer.ticketing.repository.AttendeeRepository;
import jakarta.mail.MessagingException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

@Service
public class EventCommandService {

    private final EventRepository eventRepository;
    private final AttendeeRepository attendeeRepository;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final CloudinaryService cloudinaryService;
    private final UserRepository userRepository;
    private final EventCommandPersistenceService persistenceService;

    public EventCommandService(EventRepository eventRepository,
                               AttendeeRepository attendeeRepository,
                               org.springframework.context.ApplicationEventPublisher eventPublisher,
                               CloudinaryService cloudinaryService,
                               UserRepository userRepository,
                               EventCommandPersistenceService persistenceService) {
        this.eventRepository = eventRepository;
        this.attendeeRepository = attendeeRepository;
        this.eventPublisher = eventPublisher;
        this.cloudinaryService = cloudinaryService;
        this.userRepository = userRepository;
        this.persistenceService = persistenceService;
    }

    // ─── Create ───────────────────────────────────────────────────────────────

    /**
     * Creates a new event for the given organizer.
     * If a cover image is provided, it is uploaded to Cloudinary and only the
     * secure URL is persisted — binary data is never stored in the database.
     */
    public EventResponse createEvent(UUID organizerId,
                                     String title,
                                     String description,
                                     String category,
                                     LocalDateTime eventDate,
                                     String location,
                                     Integer totalCapacity,
                                     MultipartFile coverImage,
                                     MultipartFile approvalDocument) throws IOException {
        String coverImageUrl = null;
        if (coverImage != null && !coverImage.isEmpty()) {
            coverImageUrl = cloudinaryService.uploadFile(coverImage);
        }

        String approvalDocumentUrl = null;
        if (approvalDocument != null && !approvalDocument.isEmpty()) {
            approvalDocumentUrl = cloudinaryService.uploadDocument(approvalDocument);
        }

        return persistenceService.createEvent(organizerId, title, description, category, eventDate,
                location, totalCapacity, coverImageUrl, approvalDocumentUrl);
    }

    // ─── Update ───────────────────────────────────────────────────────────────

    /**
     * Updates mutable fields of an event. Ownership verified via organizerId.
     * Pass null for coverImage to leave the existing image unchanged.
     */
    public EventResponse updateEvent(UUID eventId,
                                     UUID organizerId,
                                     String title,
                                     String description,
                                     String category,
                                     LocalDateTime eventDate,
                                     String location,
                                     Integer totalCapacity,
                                     MultipartFile coverImage,
                                     MultipartFile approvalDocument) throws IOException {
        eventRepository.findByIdAndOrganizerUserId(eventId, organizerId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Event not found or does not belong to this organizer: " + eventId));

        String coverImageUrl = null;
        if (coverImage != null && !coverImage.isEmpty()) {
            coverImageUrl = cloudinaryService.uploadFile(coverImage);
        }

        String approvalDocumentUrl = null;
        if (approvalDocument != null && !approvalDocument.isEmpty()) {
            approvalDocumentUrl = cloudinaryService.uploadDocument(approvalDocument);
        }

        return persistenceService.updateEvent(eventId, organizerId, title, description, category,
                eventDate, location, totalCapacity, coverImageUrl, approvalDocumentUrl);
    }

    // ─── Soft Delete ──────────────────────────────────────────────────────────

    /**
     * Soft-deletes an event (sets deleted_at via @SQLDelete).
     * Ownership verified via organizerId.
     */
    @Transactional
    public void deleteEvent(UUID eventId, UUID organizerId) {
        Event event = eventRepository.findByIdAndOrganizerUserId(eventId, organizerId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Event not found or does not belong to this organizer: " + eventId));
        eventRepository.delete(event); // triggers @SQLDelete
    }

    /**
     * Soft-deletes an event globally.
     * Allowed for TENANT_ADMIN of the same tenant, or ORGANIZER/CO_ORGANIZER who owns the event.
     */
    @Transactional
    public void deleteEventGlobal(UUID eventId, UUID userId, java.util.Collection<org.springframework.security.core.GrantedAuthority> authorities) {
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalArgumentException("Event not found"));

        boolean isTenantAdmin = authorities.stream().anyMatch(a -> a.getAuthority().equals("ROLE_TENANT_ADMIN"));
        boolean isOrganizer = authorities.stream().anyMatch(a -> a.getAuthority().equals("ROLE_ORGANIZER") || a.getAuthority().equals("ROLE_CO_ORGANIZER"));

        if (isTenantAdmin) {
            // Tenant admins can only delete events within their own tenant scope
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new IllegalArgumentException("User not found"));
            if (user.getTenant() == null || !event.getTenantId().equals(user.getTenant().getId())) {
                throw new SecurityException("Not authorized to delete this event.");
            }
        } else if (isOrganizer) {
            // Organizers can only delete their own events
            if (!event.getOrganizer().getUserId().equals(userId)) {
                throw new SecurityException("Not authorized to delete this event.");
            }
        } else {
            throw new SecurityException("Not authorized to delete this event.");
        }

        eventRepository.delete(event);
    }

    // ─── Postpone ─────────────────────────────────────────────────────────────

    /**
     * Postpones the event to a new date and immediately dispatches
     * HTML notification emails to all registered attendees.
     */
    @Transactional
    public EventResponse postponeEvent(UUID eventId, UUID organizerId, LocalDateTime newDate) {
        Event event = eventRepository.findByIdAndOrganizerUserId(eventId, organizerId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Event not found or does not belong to this organizer: " + eventId));

        event.setEventDate(newDate);
        Event updatedEvent = eventRepository.save(event);

        // Notify all attendees linked to this event
        List<Attendee> attendees = attendeeRepository.findByBookingEventId(eventId);
        String formattedDate = newDate.format(
                DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy 'at' h:mm a"));

        for (Attendee attendee : attendees) {
            String subject = "Important Update: " + event.getTitle() + " has been postponed";
            String body = """
                <!DOCTYPE html>
                <html>
                <body style="margin:0;padding:0;font-family:'Inter',sans-serif;background-color:#f1f5f9;">
                  <table width="100%%" cellpadding="0" cellspacing="0" style="background-color:#f1f5f9;padding:40px 20px;">
                    <tr>
                      <td align="center">
                        <table width="600" cellpadding="0" cellspacing="0" style="background-color:#ffffff;border-radius:16px;overflow:hidden;box-shadow:0 10px 25px -5px rgba(0,0,0,0.05);">
                          <tr>
                            <td style="background:linear-gradient(135deg, #1e3a8a 0%%, #4f46e5 100%%);padding:32px 40px;text-align:center;">
                              <h2 style="color:#ffffff;font-size:28px;font-weight:800;margin:0;letter-spacing:-0.5px;">EventSphere</h2>
                            </td>
                          </tr>
                          <tr>
                            <td style="padding:40px;">
                              <h1 style="color:#0f172a;font-size:24px;font-weight:700;margin-top:0;margin-bottom:24px;">Event Postponement Notice</h1>
                              <p style="color:#334155;font-size:16px;line-height:1.6;margin-top:0;">Dear <strong>%s</strong>,</p>
                              <p style="color:#334155;font-size:16px;line-height:1.6;">We are writing to inform you that <strong>%s</strong> has been rescheduled to:</p>
                              <div style="background-color:#fef2f2;border-left:4px solid #ef4444;padding:24px;border-radius:0 12px 12px 0;margin:24px 0;">
                                <p style="color:#7f1d1d;font-size:16px;font-weight:600;margin:0;">📅 New Date/Time:</p>
                                <p style="color:#991b1b;font-size:18px;font-weight:700;margin:8px 0 0 0;">%s</p>
                              </div>
                              <p style="color:#334155;font-size:16px;line-height:1.6;">Your current tickets remain valid for the new date. If you have any concerns, please reply to this email.</p>
                              <p style="color:#64748b;font-size:15px;line-height:1.6;">We apologise for any inconvenience.</p>
                            </td>
                          </tr>
                          <tr>
                            <td style="background-color:#f8fafc;padding:24px 40px;text-align:center;border-top:1px solid #e2e8f0;">
                              <p style="color:#94a3b8;font-size:12px;margin:0;">&copy; 2026 EventSphere. All rights reserved.</p>
                            </td>
                          </tr>
                        </table>
                      </td>
                    </tr>
                  </table>
                </body>
                </html>
                """.formatted(attendee.getAttendeeName(), event.getTitle(), formattedDate);
            eventPublisher.publishEvent(new AttendeeEmailEvent(attendee.getAttendeeEmail(), subject, body));
        }

        return EventResponse.from(updatedEvent);
    }

    // ─── Email Attendees ───────────────────────────────────────────────────────

    /**
     * Sends an email to all registered attendees of an event.
     */
    @Transactional
    public void emailAttendees(UUID eventId, UUID organizerId, String subject, String body) {
        Event event = eventRepository.findByIdAndOrganizerUserId(eventId, organizerId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Event not found or does not belong to this organizer: " + eventId));

        List<Attendee> attendees = attendeeRepository.findByBookingEventId(eventId);

        for (Attendee attendee : attendees) {
            String htmlBody = """
                <!DOCTYPE html>
                <html>
                <body style="margin:0;padding:0;font-family:'Inter',sans-serif;background-color:#f1f5f9;">
                  <table width="100%%" cellpadding="0" cellspacing="0" style="background-color:#f1f5f9;padding:40px 20px;">
                    <tr>
                      <td align="center">
                        <table width="600" cellpadding="0" cellspacing="0" style="background-color:#ffffff;border-radius:16px;overflow:hidden;box-shadow:0 10px 25px -5px rgba(0,0,0,0.05);">
                          <tr>
                            <td style="background:linear-gradient(135deg, #1e3a8a 0%%, #4f46e5 100%%);padding:32px 40px;text-align:center;">
                              <h2 style="color:#ffffff;font-size:28px;font-weight:800;margin:0;letter-spacing:-0.5px;">EventSphere</h2>
                            </td>
                          </tr>
                          <tr>
                            <td style="padding:40px;">
                              <h1 style="color:#0f172a;font-size:24px;font-weight:700;margin-top:0;margin-bottom:24px;">%s</h1>
                              <p style="color:#334155;font-size:16px;line-height:1.6;margin-top:0;">Dear <strong>%s</strong>,</p>
                              <p style="color:#334155;font-size:16px;line-height:1.6;">This is a message regarding <strong>%s</strong>:</p>
                              
                              <div style="background-color:#f8fafc;padding:24px;border-radius:12px;margin:24px 0;border:1px solid #e2e8f0;">
                                <p style="color:#1e293b;font-size:16px;line-height:1.6;white-space:pre-wrap;margin:0;">%s</p>
                              </div>
                              
                              <p style="color:#64748b;font-size:15px;line-height:1.6;margin-bottom:0;">— The EventSphere Team on behalf of the Organizer</p>
                            </td>
                          </tr>
                          <tr>
                            <td style="background-color:#f8fafc;padding:24px 40px;text-align:center;border-top:1px solid #e2e8f0;">
                              <p style="color:#94a3b8;font-size:12px;margin:0;">&copy; 2026 EventSphere. All rights reserved.</p>
                            </td>
                          </tr>
                        </table>
                      </td>
                    </tr>
                  </table>
                </body>
                </html>
                """.formatted(subject, attendee.getAttendeeName(), event.getTitle(), body);
            eventPublisher.publishEvent(new AttendeeEmailEvent(attendee.getAttendeeEmail(), subject, htmlBody));
        }
    }
}
