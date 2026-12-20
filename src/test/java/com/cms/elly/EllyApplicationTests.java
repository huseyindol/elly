package com.cms.elly;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Date;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.cms.dto.DtoCacheInfo;

import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class EllyApplicationTests {

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	void contextLoads() {
	}

	/** API sozlesmesi: Jackson 3 varsayilanlari tarihi "Z" ile yazar, ilkel alana null'i reddeder. */
	@Test
	void jsonContractIsUnchanged() {
		assertEquals("\"2026-12-01T07:15:30.123+00:00\"",
				objectMapper.writeValueAsString(new Date(1796109330123L)));
		assertEquals(0, objectMapper.readValue("{\"keyCount\":null}", DtoCacheInfo.class).getKeyCount());
	}

}
