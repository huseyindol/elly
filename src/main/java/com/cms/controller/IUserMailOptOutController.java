package com.cms.controller;

import org.springframework.web.bind.annotation.RequestBody;

import com.cms.dto.DtoMailOptOut;
import com.cms.entity.RootEntityResponse;

import jakarta.validation.Valid;

public interface IUserMailOptOutController {
  RootEntityResponse<Boolean> optOut(@Valid @RequestBody DtoMailOptOut dto);
}
