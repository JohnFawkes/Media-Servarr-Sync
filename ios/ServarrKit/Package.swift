// swift-tools-version:5.10
import PackageDescription

// The iPhone app's core: API models, the HTTP client and every screen's
// logic, without UIKit or SwiftUI, so it builds and tests on Linux and macOS
// as well as iOS. The SwiftUI app in ../ServarrSync depends on it.
let package = Package(
    name: "ServarrKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "ServarrKit", targets: ["ServarrKit"])],
    targets: [
        .target(name: "ServarrKit"),
        .testTarget(name: "ServarrKitTests", dependencies: ["ServarrKit"], resources: [.copy("Fixtures")]),
    ]
)
