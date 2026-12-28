package com.algotrade.authservice.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.security.internal.InternalApiFilter;
import com.algotrade.security.internal.InternalApiProperties;
import com.algotrade.security.internal.InternalHeaders;

/** The address notification-service writes to: for the service key only, and a missing user is not an error. */
class InternalUsersControllerTest {

	private static final String KEY = "internal-key-for-tests-0123456789abcdef";

	private final UserRepository users = mock(UserRepository.class);
	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new InternalUsersController(users))
			.addFilters(new InternalApiFilter(new InternalApiProperties(KEY))).build();

	@Test
	void theServiceKeyGetsTheAddressOfAnActiveUser() throws Exception {
		User user = mock(User.class);
		when(user.getId()).thenReturn(7L);
		when(user.getEmail()).thenReturn("owner@example.com");
		when(users.findById(7L)).thenReturn(Optional.of(user));

		mvc.perform(get("/internal/v1/users/7/contact").header(InternalHeaders.INTERNAL_KEY, KEY)).andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(jsonPath("$.userId").value(7)).andExpect(jsonPath("$.email").value("owner@example.com"));
		mvc.perform(get("/internal/v1/users/7/contact")).andExpect(status().isUnauthorized());
	}

	@Test
	void noActiveUserIsAnEmptyAnswer() throws Exception {
		mvc.perform(get("/internal/v1/users/9/contact").header(InternalHeaders.INTERNAL_KEY, KEY)).andExpect(status().isNoContent())
				.andExpect(content().string(""));
	}
}
