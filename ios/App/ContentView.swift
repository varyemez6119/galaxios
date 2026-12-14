import MapKit
import SwiftUI

struct ContentView: View {
    @EnvironmentObject var companion: Companion
    @EnvironmentObject var link: WatchLink
    @EnvironmentObject var navigator: Navigator
    @State private var query = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("Saat") {
                    HStack {
                        Image(systemName: link.connected ? "applewatch.radiowaves.left.and.right" : "applewatch.slash")
                            .foregroundStyle(link.connected ? .green : .orange)
                        VStack(alignment: .leading) {
                            Text(link.watchName ?? "Galaxy Watch").font(.headline)
                            Text(link.status).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    if !link.connected {
                        Button("Yeniden ara") { link.findWatch() }
                    }
                    Text("Bildirimler, aramalar ve müzik kontrolü bu uygulama kapalıyken de saatte çalışır.")
                        .font(.caption).foregroundStyle(.secondary)
                }

                Section("Apple Sağlık") {
                    if companion.healthAllowed {
                        Label("Nabız ve adımlar kaydediliyor", systemImage: "heart.fill").foregroundStyle(.pink)
                    } else {
                        Button { companion.allowHealth() } label: {
                            Label("Sağlık'a yazma izni ver", systemImage: "heart")
                        }
                    }
                    if let steps = companion.watchSteps {
                        LabeledContent("Saatte bugün", value: "\(steps) adım")
                    }
                    LabeledContent("Kaydedilen", value: "\(companion.savedRecords) kayıt")
                    if let d = companion.lastHealthSync {
                        LabeledContent("Son aktarım", value: d.formatted(date: .omitted, time: .shortened))
                    }
                }

                Section("Hava durumu") {
                    if let w = companion.weather {
                        LabeledContent(w.city.isEmpty ? "Konum" : w.city,
                                       value: "\(Int(w.temp.rounded()))° \(WeatherReport.text(w.code))")
                        LabeledContent("En yüksek / düşük", value: "\(Int(w.high.rounded()))° / \(Int(w.low.rounded()))°")
                    } else {
                        Text("Konum izni verince hava durumu saate gider").foregroundStyle(.secondary)
                    }
                    Button("Şimdi güncelle") { companion.refreshWeather(force: true) }
                }

                Section("Yol tarifi") {
                    if navigator.active {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(navigator.destinationName).font(.headline)
                            Text("\(navigator.distance) m · \(navigator.instruction)")
                        }
                        Button("Rotayı bitir", role: .destructive) { navigator.stop() }
                    } else {
                        Picker("Ulaşım", selection: $navigator.walking) {
                            Text("Araç").tag(false)
                            Text("Yürüyüş").tag(true)
                        }
                        .pickerStyle(.segmented)
                        TextField("Nereye? (ör. Kadıköy iskelesi)", text: $query)
                            .submitLabel(.search)
                            .onSubmit { navigator.search(query) }
                        ForEach(navigator.results, id: \.self) { item in
                            Button {
                                navigator.start(to: item)
                            } label: {
                                VStack(alignment: .leading) {
                                    Text(item.name ?? "").foregroundStyle(.primary)
                                    Text(item.placemark.title ?? "").font(.caption).foregroundStyle(.secondary)
                                }
                            }
                        }
                    }
                    Text("Adım adım tarif saatte görünür, dönüşlerde saat titrer.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            .navigationTitle("SaatKöprü")
        }
    }
}
