package com.sunbird.serve.volunteering;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class VolunteeringApplicationTests {

	// Tests never send real email
	@MockBean
	JavaMailSender javaMailSender;

	@Test
	void contextLoads() {
	}

}
