package com.vn.vitalcare.module.system.chat.service;

import com.vn.vitalcare.module.system.chat.api.dto.ChatRequests;
import com.vn.vitalcare.module.system.chat.api.dto.ChatResponses;
import com.vn.vitalcare.module.system.chat.repo.ConversationRepository;
import com.vn.vitalcare.module.system.chat.repo.MessageRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vn.vitalcare.module.clinic.clinic.service.ClinicService;
import com.vn.vitalcare.domain.system.chat.ChatSenderKind;
import com.vn.vitalcare.domain.clinic.clinic.Clinic;
import com.vn.vitalcare.domain.system.chat.Conversation;
import com.vn.vitalcare.domain.system.chat.Message;
import com.vn.vitalcare.module.security.rowlevel.service.RowLevelSecurity;
import com.vn.vitalcare.module.security.user.service.UserService;
import com.vn.vitalcare.shared.exception.ConflictException;
import com.vn.vitalcare.shared.exception.FieldValidationException;
import com.vn.vitalcare.shared.exception.ResourceNotFoundException;
import com.vn.vitalcare.shared.storage.FileStorage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class SupportChatTest {

    private static final UUID CLINIC = UUID.fromString("5b1f8c2e-6a3d-4f7e-9c41-2d8e0a7b3c19");

    private ConversationRepository conversations;
    private MessageRepository messages;
    private ClinicService clinics;
    private ApplicationEventPublisher events;
    private SupportChat chat;
    private final com.vn.vitalcare.module.iomt.sharing.service.SharedPatients shared = mock(com.vn.vitalcare.module.iomt.sharing.service.SharedPatients.class);
    private Conversation stored;
    private final List<Message> written = new ArrayList<>();

    @BeforeEach
    void setUp() {
        conversations = mock(ConversationRepository.class);
        messages = mock(MessageRepository.class);
        clinics = mock(ClinicService.class);
        events = mock(ApplicationEventPublisher.class);
        Clinic clinic = new Clinic();
        clinic.setClinicId(CLINIC);
        clinic.setClinicName("VitalCare Clinic");
        clinic.setOperatingStatus("OPERATING");
        when(clinics.get(CLINIC)).thenReturn(clinic);
        when(conversations.persist(any(Conversation.class))).thenAnswer(call -> {
            Conversation conversation = call.getArgument(0);
            if (conversation.getId() == null) {
                conversation.setId(9L);
            }
            stored = conversation;
            return conversation;
        });
        when(conversations.findGuest(9L)).thenAnswer(call -> Optional.ofNullable(stored));
        when(messages.save(any(Message.class))).thenAnswer(call -> {
            Message message = call.getArgument(0);
            message.setId((long) written.size() + 1);
            written.add(message);
            return message;
        });
        when(messages.findLatest(eq(9L), any())).thenAnswer(call -> written.reversed());
        RowLevelSecurity rowLevel = mock(RowLevelSecurity.class);
        when(rowLevel.byId(eq(Conversation.class), any(), any()))
                .thenReturn((root, query, cb) -> cb.conjunction());
        // The bulk read marks, against the conversation in hand: changed only when the other side wrote since.
        when(conversations.markStaffRead(anyLong(), any())).thenAnswer(call -> {
            boolean due = stored.getStaffReadAt() == null || stored.getLastMessageAt().isAfter(stored.getStaffReadAt());
            if (due) stored.setStaffReadAt(call.getArgument(1));
            return due ? 1 : 0;
        });
        when(conversations.markCustomerRead(anyLong(), any())).thenAnswer(call -> {
            boolean due = stored.getCustomerReadAt() == null || stored.getLastMessageAt().isAfter(stored.getCustomerReadAt());
            if (due) stored.setCustomerReadAt(call.getArgument(1));
            return due ? 1 : 0;
        });
        chat = new SupportChat(conversations, messages, clinics, mock(com.vn.vitalcare.module.clinic.staff.service.ClinicScope.class),
                mock(UserService.class), mock(FileStorage.class),
                rowLevel, events, mock(com.vn.vitalcare.module.system.notification.service.Notifier.class), shared, new TickingClock());
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("a guest starts with a name, a phone and a message; only the token's hash is kept")
    void guestStarts() {
        ChatResponses.GuestStarted started = chat.startAsGuest(guestStart("0901 234 567"), "1.1.1.1");

        assertEquals(9L, started.conversation().id());
        assertEquals("+84901234567", stored.getContactPhone());
        assertNotEquals(started.token(), stored.getGuestTokenHash());
        assertEquals(SupportChat.hash(started.token()), stored.getGuestTokenHash());
        assertEquals(ChatSenderKind.GUEST, stored.getLastSenderKind());
        assertEquals("Cho hỏi giờ khám", stored.getLastMessagePreview());
        assertTrue(stored.isGuest());
    }

    @Test
    @DisplayName("the right token opens the conversation; a wrong or missing one is not found")
    void guestToken() {
        String token = chat.startAsGuest(guestStart("0901234567"), "1.1.1.1").token();

        assertEquals(1, chat.guestThread(9L, token).messages().size());
        assertThrows(ResourceNotFoundException.class, () -> chat.guestThread(9L, token + "x"));
        assertThrows(ResourceNotFoundException.class, () -> chat.guestThread(9L, null));
        assertThrows(ResourceNotFoundException.class, () -> chat.sendAsGuest(9L, "", "hi", "1.1.1.1"));
    }

    @Test
    @DisplayName("one address may start five conversations an hour")
    void startLimit() {
        for (int i = 0; i < 5; i++) {
            chat.startAsGuest(guestStart("0901234567"), "2.2.2.2");
        }
        assertThrows(ConflictException.class, () -> chat.startAsGuest(guestStart("0901234567"), "2.2.2.2"));
        chat.startAsGuest(guestStart("0901234567"), "3.3.3.3");
    }

    @Test
    @DisplayName("a bad phone, an unknown clinic, a closed clinic and an empty message are refused")
    void validation() {
        assertThrows(FieldValidationException.class, () -> chat.startAsGuest(guestStart("12"), "1.1.1.1"));
        UUID unknown = UUID.randomUUID();
        when(clinics.get(unknown)).thenThrow(new ResourceNotFoundException("Clinic", unknown));
        assertThrows(FieldValidationException.class, () -> chat.startAsGuest(
                new ChatRequests.GuestStart(unknown, "Lan", "0901234567", "hi"), "1.1.1.1"));
        clinics.get(CLINIC).setOperatingStatus("INACTIVE");
        assertThrows(FieldValidationException.class, () -> chat.startAsGuest(guestStart("0901234567"), "1.1.1.1"));
        clinics.get(CLINIC).setOperatingStatus("OPERATING");

        String token = chat.startAsGuest(guestStart("0901234567"), "1.1.1.1").token();
        assertThrows(FieldValidationException.class, () -> chat.sendAsGuest(9L, token, "   ", "1.1.1.1"));
    }

    @Test
    @DisplayName("only PNG and JPEG images whose bytes match their type are taken")
    void images() {
        String token = chat.startAsGuest(guestStart("0901234567"), "1.1.1.1").token();
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

        chat.attachAsGuest(9L, token, new MockMultipartFile("file", "a.png", "image/png", png), "1.1.1.1");
        assertEquals(Message.IMAGE, written.getLast().getMessageType());
        assertEquals("[Ảnh]", stored.getLastMessagePreview());

        assertThrows(FieldValidationException.class, () -> chat.attachAsGuest(9L, token,
                new MockMultipartFile("file", "a.pdf", "application/pdf", "%PDF".getBytes()), "1.1.1.1"));
        assertThrows(FieldValidationException.class, () -> chat.attachAsGuest(9L, token,
                new MockMultipartFile("file", "a.png", "image/png", "not a png".getBytes()), "1.1.1.1"));
    }

    @Test
    @DisplayName("reading marks the conversation read only when the other side wrote since, so a nudge does not nudge back")
    void readOnce() {
        String token = chat.startAsGuest(guestStart("0901234567"), "1.1.1.1").token();
        signIn(5L);
        when(conversations.findOne(any(org.springframework.data.jpa.domain.Specification.class))).thenAnswer(call -> Optional.of(stored));
        chat.reply(9L, "Chào anh/chị");
        assertEquals(ChatSenderKind.STAFF, stored.getLastSenderKind());

        clearInvocations(events);
        chat.guestThread(9L, token);
        verify(events).publishEvent(any(ChatPublisher.Moved.class));
        clearInvocations(events);
        chat.guestThread(9L, token);
        verify(events, never()).publishEvent(any());

        // Staff opening it now changes nothing either: staff wrote last.
        chat.staffThread(9L);
        verify(events, never()).publishEvent(any());
    }

    @Test
    @DisplayName("a staff reply is read by the guest once they open it; the guest writing reopens a closed conversation")
    void readAndReopen() {
        String token = chat.startAsGuest(guestStart("0901234567"), "1.1.1.1").token();
        signIn(5L);
        when(conversations.findOne(any(org.springframework.data.jpa.domain.Specification.class))).thenAnswer(call -> Optional.of(stored));
        chat.reply(9L, "Chào anh/chị");
        assertFalse(chat.staffThread(9L).messages().getLast().read());

        chat.guestThread(9L, token);
        signIn(5L);
        assertTrue(chat.staffThread(9L).messages().getLast().read());

        chat.setOpen(9L, false);
        assertEquals(Conversation.CLOSED, stored.getStatus());
        chat.sendAsGuest(9L, token, "Còn một câu nữa", "1.1.1.1");
        assertEquals(Conversation.OPEN, stored.getStatus());
    }

    @Test
    @DisplayName("a customer reaches only their own conversations")
    void ownOnly() {
        signIn(77L);
        when(conversations.findOwn(anyLong(), eq(77L))).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> chat.ownThread(9L));
        assertThrows(ResourceNotFoundException.class, () -> chat.sendAsCustomer(9L, "hi"));
    }

    /** A second later on every reading, so "after" and "before" mean something between two steps. */
    private static final class TickingClock extends Clock {
        private final java.util.concurrent.atomic.AtomicLong seconds = new java.util.concurrent.atomic.AtomicLong();

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.parse("2026-10-30T03:00:00Z").plusSeconds(seconds.incrementAndGet());
        }
    }

    private static ChatRequests.GuestStart guestStart(String phone) {
        return new ChatRequests.GuestStart(CLINIC, "Nguyễn Thị Lan", phone, "Cho hỏi giờ khám");
    }

    @Test
    @DisplayName("BF-06: a caregiver writes about a patient only under a grant in force, only to a clinic that knows them, and loses the thread when the grant ends")
    void caregiver() {
        signIn(7L);
        com.vn.vitalcare.domain.care.customer.Customer patient = new com.vn.vitalcare.domain.care.customer.Customer();
        org.springframework.test.util.ReflectionTestUtils.setField(patient, "id", 37L);
        patient.setFullName("Trần Thu Trang");
        com.vn.vitalcare.domain.iomt.sharing.SharingPermission grant = new com.vn.vitalcare.domain.iomt.sharing.SharingPermission();
        grant.setCustomer(patient);
        com.vn.vitalcare.domain.security.user.User caregiver = mock(com.vn.vitalcare.domain.security.user.User.class);
        when(caregiver.getFullName()).thenReturn("Người chăm sóc");
        UserService users = (UserService) org.springframework.test.util.ReflectionTestUtils.getField(chat, "users");
        when(users.getMany(List.of(7L))).thenReturn(List.of(caregiver));

        // No grant: the service says so as a 404, and nothing is written.
        when(shared.require(eq(37L), any())).thenThrow(new ResourceNotFoundException("Shared patient", 37L));
        assertThrows(ResourceNotFoundException.class, () -> chat.startAsCustomer(new ChatRequests.OwnStart(CLINIC, "Mẹ tôi sốt", 37L)));
        assertTrue(written.isEmpty());

        // A grant, but a clinic that never saw the patient.
        org.mockito.Mockito.reset(shared);
        when(shared.require(eq(37L), any())).thenReturn(grant);
        when(shared.mine()).thenReturn(List.of(grant));
        when(conversations.clinicsKnowing(37L)).thenReturn(List.of());
        assertThrows(FieldValidationException.class, () -> chat.startAsCustomer(new ChatRequests.OwnStart(CLINIC, "Mẹ tôi sốt", 37L)));

        // The patient's clinic: a conversation of the caregiver's, about the patient.
        when(conversations.clinicsKnowing(37L)).thenReturn(List.of(CLINIC));
        when(conversations.findOwnAboutAt(7L, CLINIC, 37L)).thenReturn(Optional.empty());
        when(conversations.findOwn(eq(9L), eq(7L))).thenAnswer(call -> Optional.ofNullable(stored));
        var thread = chat.startAsCustomer(new ChatRequests.OwnStart(CLINIC, "Mẹ tôi sốt", 37L));
        assertEquals(7L, stored.getCustomerUserId());
        assertEquals(37L, stored.getAboutCustomerId());
        assertEquals("Trần Thu Trang", ((ChatResponses.Own) thread.conversation()).aboutName());

        // Revoked: the thread is gone at once, for reading and for writing.
        when(shared.mine()).thenReturn(List.of());
        assertThrows(ResourceNotFoundException.class, () -> chat.ownThread(9L));
        assertThrows(ResourceNotFoundException.class, () -> chat.sendAsCustomer(9L, "Còn đó không?"));
    }

    private static void signIn(long userId) {
        Jwt token = Jwt.withTokenValue("test").header("alg", "none").subject(String.valueOf(userId))
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(token));
    }
// ---- FE-15 staff side and the conversation list (Report-5.1, sheet BE_Gaps) ----

    private static Conversation conversation(long id, Long about) {
        Conversation c = new Conversation();
        org.springframework.test.util.ReflectionTestUtils.setField(c, "id", id);
        if (about != null) c.setAbout(about, "Bé Na");
        return c;
    }

    @Test
    @DisplayName("BG-06 a member of staff follows their own clinic; somebody tied to none, every clinic still operating")
    void followedClinics() {
        com.vn.vitalcare.module.clinic.staff.service.ClinicScope scope = mock(com.vn.vitalcare.module.clinic.staff.service.ClinicScope.class);
        SupportChat staffChat = new SupportChat(conversations, messages, clinics, scope, mock(UserService.class), mock(FileStorage.class),
                mock(RowLevelSecurity.class), events, mock(com.vn.vitalcare.module.system.notification.service.Notifier.class), shared, new TickingClock());
        when(scope.currentClinicId()).thenReturn(Optional.of(CLINIC));
        assertEquals(List.of(CLINIC), staffChat.followedClinics());
        when(scope.currentClinicId()).thenReturn(Optional.empty());
        com.vn.vitalcare.domain.clinic.clinic.Clinic open = new com.vn.vitalcare.domain.clinic.clinic.Clinic();
        open.setClinicId(CLINIC);
        open.setOperatingStatus("OPERATING");
        com.vn.vitalcare.domain.clinic.clinic.Clinic closed = new com.vn.vitalcare.domain.clinic.clinic.Clinic();
        closed.setClinicId(java.util.UUID.randomUUID());
        closed.setOperatingStatus("SUSPENDED");
        when(clinics.listAll()).thenReturn(List.of(open, closed));
        assertEquals(List.of(CLINIC), staffChat.followedClinics());
    }

    @Test
    @DisplayName("BG-07 unread counts per conversation for the inbox; an empty page asks nothing")
    void unreadByStaff() {
        assertEquals(java.util.Map.of(), chat.unreadByStaff(List.of()));
        org.mockito.Mockito.verifyNoInteractions(messages);
        when(messages.countUnreadByStaff(any(), any())).thenReturn(List.<Object[]>of(new Object[] {3L, 2L}));
        assertEquals(java.util.Map.of(3L, 2L), chat.unreadByStaff(List.of(conversation(3L, null))));
    }

    @Test
    @DisplayName("BG-08 my conversations: one about a patient no longer shared with me is hidden; unread counts shown")
    void ownListFollowsTheGrant() {
        signIn(77L);
        when(shared.mine()).thenReturn(List.of());
        when(conversations.findOwn(77L)).thenReturn(List.of(conversation(1L, null), conversation(2L, 900L)));
        when(messages.countUnreadByCustomer(any(), any())).thenReturn(List.<Object[]>of(new Object[] {1L, 4L}));
        List<ChatResponses.Own> mine = chat.ownList();
        assertEquals(List.of(1L), mine.stream().map(ChatResponses.Own::id).toList());
        assertEquals(4L, mine.get(0).unread());
    }

    @Test
    @DisplayName("BG-09 which clinics know a patient: only for a caregiver the patient shares with")
    void clinicsAboutNeedsAGrant() {
        signIn(77L);
        when(shared.require(eq(900L), any())).thenThrow(new ResourceNotFoundException("Shared patient", 900L));
        assertThrows(ResourceNotFoundException.class, () -> chat.clinicsAbout(900L));
        org.mockito.Mockito.verify(conversations, org.mockito.Mockito.never()).clinicsKnowing(any());
    }
}

