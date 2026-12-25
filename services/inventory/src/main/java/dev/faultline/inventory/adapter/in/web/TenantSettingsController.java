package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.adapter.in.web.generated.TenantSetting;
import dev.faultline.inventory.adapter.in.web.generated.TenantSettingValues;
import dev.faultline.inventory.adapter.in.web.generated.TenantSettings;
import dev.faultline.inventory.adapter.in.web.generated.TenantSettingsApi;
import dev.faultline.inventory.application.Tenants;
import dev.faultline.inventory.domain.Tenant;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.tenancy.SettingRules;
import dev.faultline.platform.tenancy.SettingRules.Setting;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import dev.faultline.platform.web.Versions;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class TenantSettingsController implements TenantSettingsApi {

  private final Tenants tenants;

  TenantSettingsController(Tenants tenants) {
    this.tenants = tenants;
  }

  @Override
  @RequiresPermission(Permission.TENANT_SETTING_MANAGE)
  public ResponseEntity<TenantSettings> getTenantSettings() {
    return answer(tenants.get(own()));
  }

  @Override
  @RequiresPermission(Permission.TENANT_SETTING_MANAGE)
  public ResponseEntity<TenantSettings> replaceTenantSettings(
      String ifMatch, TenantSettingValues body) {
    if (body.getSettings() == null) {
      throw Problems.invalid("/settings", "settings must be an object");
    }
    List<FieldError> faults =
        SettingRules.faults(body.getSettings()).entrySet().stream()
            .map(fault -> new FieldError("/settings/" + pointer(fault.getKey()), fault.getValue()))
            .toList();
    if (!faults.isEmpty()) {
      throw Problems.refusal(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "settings-refused",
          "A setting is unknown or outside its limits.",
          faults);
    }
    return answer(
        tenants.changeSettings(
            own(), Versions.wanted(ifMatch), SettingRules.withoutDefaults(body.getSettings())));
  }

  private static UUID own() {
    return TenantContext.current().orElseThrow();
  }

  private static String pointer(String key) {
    return key.replace("~", "~0").replace("/", "~1");
  }

  private static ResponseEntity<TenantSettings> answer(Tenant tenant) {
    return ResponseEntity.ok()
        .eTag(Versions.tag(tenant.version()))
        .body(
            new TenantSettings(
                SettingRules.all().stream().map(setting -> shown(setting, tenant)).toList()));
  }

  private static TenantSetting shown(Setting setting, Tenant tenant) {
    return new TenantSetting(
        setting.key(),
        TenantSetting.TypeEnum.valueOf(setting.type().name().toUpperCase(Locale.ROOT)),
        setting.title(),
        setting.help(),
        tenant.settings().getOrDefault(setting.key(), setting.standard()),
        setting.standard(),
        setting.minimum(),
        setting.maximum(),
        setting.unit());
  }
}
