package com.cms.controller;

import org.springframework.web.bind.annotation.RequestBody;

import com.cms.entity.RootEntityResponse;

import tools.jackson.databind.JsonNode;

public interface IUserAccountController {
  RootEntityResponse<JsonNode> getMyData();

  RootEntityResponse<JsonNode> saveMyData(@RequestBody JsonNode data);

  RootEntityResponse<Boolean> deleteMyAccount();
}
