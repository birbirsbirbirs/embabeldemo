package co.ptm.embabeldemo.shopping;

import co.ptm.embabeldemo.web.LocalWebTools;
import com.embabel.agent.api.annotation.AchievesGoal;
import com.embabel.agent.api.annotation.Action;
import com.embabel.agent.api.annotation.Agent;
import com.embabel.agent.api.annotation.Export;
import com.embabel.agent.api.common.Ai;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

record VendorSuggestions(List<Vendor> vendors) {}

record VendorOffers(List<ItemFromVendor> offers) {}

record VendorOfferDetails(
    Double price,
    String urlLink,
    boolean shipsToLocation,
    String availabilityEvidence,
    String availabilitySourceUrl) {}

record VendorOfferChoice(int offerIndex) {}

record ShoppingContext(Item item, ShoppingLocation location) {}

@Agent(
    name = "OnlineShoppingAssistant",
    description = "Finds online vendors for an item, compares offers, and recommends one",
    beanName = "onlineShoppingAssistant")
public class ShoppingService {

  private static final int MAX_VENDORS = 3;

  private final LocalWebTools webTools;

  public ShoppingService(LocalWebTools webTools) {
    this.webTools = webTools;
  }

  @Action
  VendorSuggestions findVendors(ShoppingContext context, Ai ai) {
    var item = context.item();
    var location = context.location();
    return ai.withDefaultLlm()
        .withToolObject(webTools)
        .createObject(
            """
                                Use live web search to find minimum 2 and maximum 3 real online vendors that sell this item
                                and serve the customer's current location. Prefer vendors with a local
                                storefront or explicit shipping to this destination. Do not include
                                vendors that do not serve this location.

                                Item name: %s
                                Item description: %s
                                Customer location: %s

                                Verify each vendor's official website from web results and return its
                                name and website URL. Return fewer than 2 if fewer can be verified.
                                """
                .formatted(item.name(), item.description(), location.displayName()),
            VendorSuggestions.class);
  }

  @Action
  VendorOffers gatherOffers(ShoppingContext context, VendorSuggestions vendorSuggestions, Ai ai) {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures =
          vendorSuggestions.vendors().stream()
              .limit(MAX_VENDORS)
              .map(
                  vendor ->
                      CompletableFuture.supplyAsync(() -> getOffer(context, vendor, ai), executor))
              .toList();

      CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
      var offers = futures.stream().map(CompletableFuture::join).flatMap(Optional::stream).toList();
      if (offers.isEmpty()) {
        throw new IllegalStateException(
            "Web search found no offers with a verifiable price and purchase URL that ships to "
                + context.location().displayName()
                + ".");
      }
      return new VendorOffers(offers);
    }
  }

  private Optional<ItemFromVendor> getOffer(ShoppingContext context, Vendor vendor, Ai ai) {
    var item = context.item();
    var location = context.location();
    var details =
        ai.withDefaultLlm()
            .withToolObject(webTools)
            .createObject(
                """
                Use live web search and fetch this vendor's current shipping/availability
                information and the item's product page. Confirm that this vendor can sell
                and ship this item to the customer's exact location. Use explicit evidence
                from the vendor's current website or search results; do not assume that
                international shipping or regional availability is supported.

                Item: %s
                Description: %s
                Vendor: %s
                Official vendor website: %s
                Customer location: %s

                Return the current price, exact direct product URL, a boolean indicating
                whether the vendor serves this location, a short quote/fact supporting that
                decision, and the URL of the vendor's official page containing that evidence.
                Only return a price and product URL actually found on the live vendor page.
                If the location, official availability source, or either purchase detail
                cannot be verified, set shipsToLocation to false.
                """
                    .formatted(
                        item.name(),
                        item.description(),
                        vendor.name(),
                        vendor.website(),
                        location.displayName()),
                VendorOfferDetails.class);

    if (!details.shipsToLocation()
        || isBlank(details.availabilityEvidence())
        || !isOfficialVendorUrl(details.availabilitySourceUrl(), vendor.website())
        || !isValidPrice(details.price())
        || !isValidPurchaseUrl(details.urlLink())) {
      return Optional.empty();
    }
    return Optional.of(
        new ItemFromVendor(
            vendor,
            item,
            details.price(),
            details.urlLink(),
            location,
            details.availabilityEvidence(),
            details.availabilitySourceUrl()));
  }

  @AchievesGoal(
      description = "Recommend the best vendor offer for an item",
      export =
          @Export(
              remote = true,
              name = "recommendOnlineVendor",
              startingInputTypes = {ShoppingContext.class}))
  @Action
  ItemFromVendor recommendOffer(ShoppingContext context, VendorOffers vendorOffers, Ai ai) {
    var choice =
        ai.withDefaultLlm()
            .createObject(
                """
                        Compare these web-verified offers and choose the best purchase option for
                        the requested item. Prefer an exact product match and then the lowest
                        listed price. Every candidate has a non-null price, direct product URL,
                        and web evidence that it serves the customer's location.
                        Return only the zero-based index of the selected candidate.

                        Item: %s
                        Customer location: %s
                        Offers:
                        %s
                        """
                    .formatted(
                        context.item().name(),
                        context.location().displayName(),
                        formatOffers(vendorOffers.offers())),
                VendorOfferChoice.class);

    if (choice.offerIndex() < 0 || choice.offerIndex() >= vendorOffers.offers().size()) {
      throw new IllegalStateException(
          "The model selected an offer index outside the verified results.");
    }
    return vendorOffers.offers().get(choice.offerIndex());
  }

  private boolean isValidPrice(Double price) {
    return price != null && Double.isFinite(price) && price > 0;
  }

  private boolean isValidPurchaseUrl(String url) {
    if (url == null || url.isBlank()) {
      return false;
    }
    try {
      var uri = URI.create(url);
      return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
          && uri.getHost() != null;
    } catch (IllegalArgumentException ex) {
      return false;
    }
  }

  private String formatOffers(List<ItemFromVendor> offers) {
    return IntStream.range(0, offers.size())
        .mapToObj(
            index -> {
              var offer = offers.get(index);
              return """
                        [%d]
                          Vendor: %s
                          Item: %s
                          Price: %s
                          Purchase URL: %s
                          Verified location: %s
                          Availability evidence: %s
                          Availability source: %s
                        """
                  .formatted(
                      index,
                      offer.vendor().name(),
                      offer.item().name(),
                      offer.price(),
                      offer.urlLink(),
                      offer.checkedLocation().displayName(),
                      offer.availabilityEvidence(),
                      offer.availabilitySourceUrl());
            })
        .collect(java.util.stream.Collectors.joining());
  }

  private boolean isOfficialVendorUrl(String url, String vendorWebsite) {
    if (!isValidPurchaseUrl(url) || !isValidPurchaseUrl(vendorWebsite)) {
      return false;
    }
    var sourceHost = URI.create(url).getHost().toLowerCase(java.util.Locale.ROOT);
    var vendorHost = URI.create(vendorWebsite).getHost().toLowerCase(java.util.Locale.ROOT);
    if (sourceHost.startsWith("www.")) {
      sourceHost = sourceHost.substring(4);
    }
    if (vendorHost.startsWith("www.")) {
      vendorHost = vendorHost.substring(4);
    }
    return sourceHost.equals(vendorHost) || sourceHost.endsWith("." + vendorHost);
  }

  private boolean isBlank(String value) {
    return value == null || value.isBlank();
  }
}
