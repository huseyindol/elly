package com.cms.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** E-postadaki sıfırlama anahtarı ve yeni şifre. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class DtoPasswordReset {
  @NotBlank(message = "Token is required")
  private String token;

  @NotBlank(message = "Password is required")
  @Pattern(
      regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).{8,}$",
      message = "Password must be at least 8 characters and contain at least one uppercase letter, one lowercase letter, and one digit"
  )
  private String password;
}
