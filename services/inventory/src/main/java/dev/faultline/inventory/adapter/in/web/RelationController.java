package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.adapter.in.web.generated.NewRelation;
import dev.faultline.inventory.adapter.in.web.generated.Relation;
import dev.faultline.inventory.adapter.in.web.generated.RelationPage;
import dev.faultline.inventory.adapter.in.web.generated.RelationType;
import dev.faultline.inventory.adapter.in.web.generated.RelationView;
import dev.faultline.inventory.adapter.in.web.generated.RelationsApi;
import dev.faultline.inventory.adapter.in.web.generated.ResourceKind;
import dev.faultline.inventory.adapter.in.web.generated.ResourceName;
import dev.faultline.inventory.application.RelationStore.Seen;
import dev.faultline.inventory.application.Relations;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Pages;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import dev.faultline.platform.web.Versions;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RelationController implements RelationsApi {

  private static final UUID START = new UUID(0, 0);

  private record Needed(String pointer, @Nullable Object value) {}

  private final Relations relations;

  RelationController(Relations relations) {
    this.relations = relations;
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_READ)
  public ResponseEntity<RelationPage> listRelations(
      UUID id, @Nullable String asOf, Integer limit, @Nullable String cursor) {
    Pages<Seen> page =
        Pages.of(
            relations.of(
                id,
                Places.moment(asOf),
                Pages.after(cursor, START, UUID::fromString),
                Pages.oneMoreThan(limit)),
            limit,
            last -> last.relation().id().toString());
    return ResponseEntity.ok(
        new RelationPage(
            page.items().stream()
                .map(
                    seen ->
                        new RelationView(
                            shown(seen.relation()),
                            new ResourceName(
                                seen.other().id(),
                                ResourceKind.valueOf(seen.other().kind().name()),
                                seen.other().name(),
                                seen.other().dn())))
                .toList(),
            page.nextCursor()));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<Relation> createRelation(String idempotencyKey, NewRelation body) {
    List<FieldError> missing =
        Stream.of(
                new Needed("/type", body.getType()),
                new Needed("/fromId", body.getFromId()),
                new Needed("/toId", body.getToId()))
            .filter(needed -> needed.value() == null)
            .map(needed -> new FieldError(needed.pointer(), "must be given"))
            .toList();
    if (!missing.isEmpty()) {
      throw Problems.invalid(missing);
    }
    var made =
        relations.create(
            dev.faultline.inventory.domain.RelationType.valueOf(body.getType().name()),
            body.getFromId(),
            body.getToId());
    return ResponseEntity.status(HttpStatus.CREATED)
        .eTag(Versions.tag(made.version()))
        .body(shown(made));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<Void> removeRelation(String ifMatch, UUID id) {
    relations.remove(id, Versions.wanted(ifMatch));
    return ResponseEntity.noContent().build();
  }

  private static Relation shown(dev.faultline.inventory.domain.Relation relation) {
    return new Relation(
        relation.id(),
        RelationType.valueOf(relation.type().name()),
        relation.fromId(),
        relation.toId(),
        relation.version());
  }
}
