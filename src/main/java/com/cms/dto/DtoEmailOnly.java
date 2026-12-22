package com.cms.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Yalnız e-posta taşıyan istek: şifre sıfırlama ve doğrulama postasını yeniden isteme. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class DtoEmailOnly {
  @NotBlank(message = "Email is required")
  @Email(message = "Email should be valid")
  private String email;
}
