package com.cms.controller.impl;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cms.controller.IUserMailOptOutController;
import com.cms.dto.DtoMailOptOut;
import com.cms.entity.RootEntityResponse;
import com.cms.service.IUserAccountService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/** Bildirim postasındaki tek tıkla kapatma; yalnız public URL'den: /api/v1/public/{tid}/user-data/opt-out */
@RestController
@RequestMapping("/api/v1/user-data")
@RequiredArgsConstructor
public class UserMailOptOutController extends BaseController implements IUserMailOptOutController {

  private final IUserAccountService userAccountService;

  @Override
  @PostMapping("/opt-out")
  public RootEntityResponse<Boolean> optOut(@Valid @RequestBody DtoMailOptOut dto) {
    userAccountService.optOutOfMail(dto.getToken());
    return ok(true);
  }
}
