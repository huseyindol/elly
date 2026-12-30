package com.cms.dto;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Mac ajanından yetkili kullanıcılara ortam sesi uyarısı gönderme isteği: {@code POST /api/v1/notifications/device-alert}. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class DtoDeviceAlertRequest {

  @NotEmpty
  @Size(max = 5)
  private List<Long> targetUserIds;

  @NotBlank
  @Size(max = 120)
  private String title;

  @NotBlank
  @Size(max = 300)
  private String message;

  private Double peakDb;
}
